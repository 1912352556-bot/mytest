<script setup lang="ts">
/**
 * 配送轨迹页面
 *
 * 实时位置与已走路径均来自后端轨迹表（t_delivery_track）：
 * - 开始配送后，服务端按地图规划路线持续推进配送员位置（60km/h）
 * - 页面每 2 秒拉取一次轨迹与任务状态，绿色实线为已走过路径，灰色虚线为规划路线，蓝色圆点为当前位置
 * - 到达终点后后端自动把任务/订单更新为「已送达 / 已完成」，页面同步刷新
 */
import { ref, onMounted, computed, onUnmounted, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getDeliveryTaskDetail, getDeliveryTrack } from '@/api/delivery'
import {
  buildRouteForTask,
  calculateDistanceKm,
  generateFixedStart,
  resolveTaskDestination
} from '@/utils/routePlanner'

const router = useRouter()
const route = useRoute()

const loading = ref(false)
const taskDetail = ref<DeliveryTask | null>(null)
const trackList = ref<DeliveryTrack[]>([])
const mapContainer = ref<HTMLElement>()
const mapLoaded = ref(false)
const mapLoading = ref(true)
const mapFailed = ref(false)

const totalKm = ref(0)
const traveledKm = ref(0)
const remainingKm = ref(0)
const progressPercent = ref(0)
const lastUpdateTime = ref('-')
const lastPositionText = ref('-')

let mapInstance: any = null
let plannedLine: any = null
let traveledLine: any = null
let currentMarker: any = null
let startMarker: any = null
let endMarker: any = null

let routePoints: [number, number][] = []
let routeCumDist: number[] = []
let routeTotalKm = 0

const POLL_MS = 2000
let pollTimer: ReturnType<typeof setInterval> | null = null
let pollBusy = false
let mapInitializing = false
let mapLoadTimer: ReturnType<typeof setTimeout> | null = null
const STORAGE_KEY = 'delivery-track-route'

const taskId = computed(() => route.params.id as string)

const reversedTracks = computed(() => [...trackList.value].reverse().slice(0, 30))

const statusText = (status: number) => {
  const map: Record<number, string> = { 0: '待取货', 1: '配送中', 2: '已送达', 3: '异常' }
  return map[status] || '未知'
}

const statusTagType = (status: number) => {
  const map: Record<number, string> = { 0: 'warning', 1: 'primary', 2: 'success', 3: 'danger' }
  return map[status] || 'info'
}

const goBack = () => {
  router.push('/delivery/task')
}

const fetchTaskDetail = async () => {
  if (!taskId.value) return
  loading.value = true
  try {
    const res = await getDeliveryTaskDetail(taskId.value)
    taskDetail.value = res.data.data
  } catch (error) {
    ElMessage.error('获取配送任务详情失败')
    console.error('获取配送任务详情失败:', error)
  } finally {
    loading.value = false
  }
}

const refreshTaskStatus = async () => {
  if (!taskId.value) return
  try {
    const res = await getDeliveryTaskDetail(taskId.value)
    taskDetail.value = res.data.data
  } catch (error) {
    /* 忽略轮询错误 */
  }
}

const fetchTrack = async () => {
  if (!taskId.value) return
  try {
    const res = await getDeliveryTrack(taskId.value)
    trackList.value = res.data.data || []
  } catch (error) {
    console.error('获取配送轨迹失败:', error)
  }
}

/* 缓存开始配送时前端传给后端的路线，保证轨迹页与后端推进路线一致 */
const loadCachedRoute = (id: string): [number, number][] | null => {
  try {
    const raw = sessionStorage.getItem(`${STORAGE_KEY}-${id}`)
    if (!raw) return null
    const pts = JSON.parse(raw)
    if (Array.isArray(pts) && pts.length >= 2) {
      return pts.map((p: any) => [Number(p[0]), Number(p[1])] as [number, number])
    }
  } catch (e) {
    /* ignore */
  }
  return null
}

const buildRouteMetrics = (pts: [number, number][]) => {
  routePoints = pts
  routeCumDist = [0]
  for (let i = 1; i < pts.length; i++) {
    routeCumDist.push(
      routeCumDist[i - 1] + calculateDistanceKm(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1])
    )
  }
  routeTotalKm = routeCumDist[routeCumDist.length - 1] || 0
  totalKm.value = routeTotalKm
}

const pointAtDistance = (dist: number): [number, number] => {
  if (!routePoints.length) return [0, 0]
  if (dist <= 0) return routePoints[0]
  if (dist >= routeTotalKm) return routePoints[routePoints.length - 1]
  let idx = 1
  while (idx < routeCumDist.length && routeCumDist[idx] < dist) idx++
  const d0 = routeCumDist[idx - 1]
  const d1 = routeCumDist[idx]
  const ratio = d1 > d0 ? (dist - d0) / (d1 - d0) : 0
  const [lng1, lat1] = routePoints[idx - 1]
  const [lng2, lat2] = routePoints[idx]
  return [lng1 + (lng2 - lng1) * ratio, lat1 + (lat2 - lat1) * ratio]
}

const distanceAlongRoute = (lng: number, lat: number): number => {
  let bestDist = Infinity
  let bestCum = 0
  for (let i = 0; i < routePoints.length; i++) {
    const d = calculateDistanceKm(lng, lat, routePoints[i][0], routePoints[i][1])
    if (d < bestDist) {
      bestDist = d
      bestCum = routeCumDist[i] || 0
    }
  }
  return bestCum
}

const buildPointMarkerHtml = (text: string, color: string) => `<div style="
  width: 32px;
  height: 32px;
  background: ${color};
  border-radius: 50% 50% 50% 0;
  transform: rotate(-45deg);
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 2px 6px rgba(0,0,0,0.3);
  border: 2px solid #fff;
"><span style="
  color: #fff;
  font-size: 14px;
  font-weight: bold;
  transform: rotate(45deg);
">${text}</span></div>`

const currentMarkerHtml = `<div style="
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: #2563eb;
  border: 3px solid #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  font-size: 12px;
  font-weight: 700;
  box-shadow: 0 0 0 5px rgba(37,99,235,0.25), 0 2px 6px rgba(0,0,0,0.35);
">车</div>`

const setCurrentMarker = (lng: number, lat: number) => {
  if (!mapInstance) return
  if (!currentMarker) {
    currentMarker = new AMap.Marker({
      position: new AMap.LngLat(lng, lat),
      content: currentMarkerHtml,
      anchor: 'center',
      zIndex: 130,
      title: '配送员当前位置'
    })
    mapInstance.add(currentMarker)
  } else {
    currentMarker.setPosition(new AMap.LngLat(lng, lat))
  }
}

const updateMapFromTracks = () => {
  const pts = trackList.value.map(
    (t) => [Number(t.longitude), Number(t.latitude)] as [number, number]
  )

  if (mapInstance && pts.length >= 2) {
    const path = pts.map((p) => new AMap.LngLat(p[0], p[1]))
    if (!traveledLine) {
      traveledLine = new AMap.Polyline({
        path,
        strokeColor: '#16a34a',
        strokeWeight: 6,
        strokeOpacity: 0.9,
        lineJoin: 'round',
        lineCap: 'round',
        zIndex: 70
      })
      mapInstance.add(traveledLine)
    } else {
      traveledLine.setPath(path)
    }
  } else if (traveledLine && mapInstance) {
    mapInstance.remove(traveledLine)
    traveledLine = null
  }

  if (pts.length) {
    const last = pts[pts.length - 1]
    setCurrentMarker(last[0], last[1])
  } else if (routePoints.length && taskDetail.value?.deliveryStatus === 1) {
    const [lng, lat] = pointAtDistance(0)
    setCurrentMarker(lng, lat)
  } else if (currentMarker && mapInstance) {
    mapInstance.remove(currentMarker)
    currentMarker = null
  }

  let traveled = 0
  for (let i = 1; i < pts.length; i++) {
    traveled += calculateDistanceKm(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1])
  }
  traveledKm.value = traveled
  if (routePoints.length && pts.length) {
    const last = pts[pts.length - 1]
    const along = distanceAlongRoute(last[0], last[1])
    remainingKm.value = Math.max(0, routeTotalKm - along)
    progressPercent.value = routeTotalKm > 0 ? Math.min(100, (along / routeTotalKm) * 100) : 0
  } else {
    remainingKm.value = routeTotalKm
    progressPercent.value = 0
  }
  if (trackList.value.length) {
    const latest = trackList.value[trackList.value.length - 1]
    lastUpdateTime.value = latest.recordTime || '-'
    lastPositionText.value =
      latest.address ||
      `${Number(latest.longitude).toFixed(5)}, ${Number(latest.latitude).toFixed(5)}`
  } else {
    lastUpdateTime.value = '-'
    lastPositionText.value = '-'
  }
}

const initMap = async () => {
  if (mapInitializing) return
  mapLoading.value = true
  mapFailed.value = false
  if (!mapContainer.value || typeof AMap === 'undefined') {
    mapLoading.value = false
    mapFailed.value = true
    return
  }
  mapInitializing = true
  if (mapLoadTimer) {
    clearTimeout(mapLoadTimer)
    mapLoadTimer = null
  }
  try {

  if (mapInstance) {
    mapInstance.destroy()
    mapInstance = null
  }
  plannedLine = null
  traveledLine = null
  currentMarker = null
  startMarker = null
  endMarker = null
  routePoints = []
  routeCumDist = []
  routeTotalKm = 0

  let endLng: number
  let endLat: number
  const dest = await resolveTaskDestination(taskDetail.value || {})
  if (dest) {
    endLng = dest[0]
    endLat = dest[1]
  } else {
    ElMessage.warning('地址定位失败，使用默认位置')
    endLng = 116.397428
    endLat = 39.90923
  }

  const seed = taskDetail.value?.orderId?.toString() || taskDetail.value?.deliveryNo || 'default'
  const start = generateFixedStart(endLng, endLat, seed)

  mapInstance = new AMap.Map(mapContainer.value, {
    zoom: 14,
    center: new AMap.LngLat(endLng, endLat),
    viewMode: '2D',
    resizeEnable: true
  })
  let completeFired = false
  mapInstance.on('complete', () => {
    completeFired = true
    mapLoading.value = false
    mapFailed.value = false
    if (mapInstance) {
      mapInstance.resize()
    }
  })
  mapLoadTimer = setTimeout(() => {
    if (!completeFired) {
      mapLoading.value = false
      mapFailed.value = true
    }
  }, 12000)

  startMarker = new AMap.Marker({
    position: new AMap.LngLat(start[0], start[1]),
    content: buildPointMarkerHtml('起', '#67C23A'),
    title: '取货点',
    anchor: 'bottom-center'
  })
  endMarker = new AMap.Marker({
    position: new AMap.LngLat(endLng, endLat),
    content: buildPointMarkerHtml('终', '#16A34A'),
    title: '配送终点',
    anchor: 'bottom-center'
  })
  mapInstance.add([startMarker, endMarker])

  /* 优先使用开始配送时传入后端的路线（保证与后端推进路线一致），否则重新规划 */
  let pts = loadCachedRoute(taskId.value)
  if (!pts) {
    pts = await buildRouteForTask(taskDetail.value || {})
  }
  buildRouteMetrics(pts)

  plannedLine = new AMap.Polyline({
    path: pts.map((p) => new AMap.LngLat(p[0], p[1])),
    strokeColor: '#94a3b8',
    strokeWeight: 5,
    strokeOpacity: 0.9,
    strokeStyle: 'dashed',
    strokeDasharray: [10, 10],
    lineJoin: 'round',
    lineCap: 'round',
    zIndex: 40,
    showDir: false
  })
  mapInstance.add(plannedLine)
  mapInstance.resize()
  mapInstance.setFitView([startMarker, endMarker, plannedLine])
  mapLoaded.value = true
  updateMapFromTracks()
  } finally {
    mapInitializing = false
  }
}

/* 重新加载地图（地图瓦片加载失败或渲染异常时手动重试） */
const reloadMap = async () => {
  await initMap()
}

/* 轮询：拉取轨迹 + 任务状态（到达后后端自动改为已送达） */
const poll = async () => {
  if (pollBusy) return
  pollBusy = true
  try {
    await fetchTrack()
    await refreshTaskStatus()
    updateMapFromTracks()
  } finally {
    pollBusy = false
  }
}

const startPolling = () => {
  stopPolling()
  pollTimer = setInterval(() => {
    poll()
  }, POLL_MS)
}

const stopPolling = () => {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

onMounted(async () => {
  await fetchTaskDetail()
  await fetchTrack()
  await initMap()
  startPolling()
})

onUnmounted(() => {
  stopPolling()
  if (mapLoadTimer) {
    clearTimeout(mapLoadTimer)
    mapLoadTimer = null
  }
  if (mapInstance) {
    mapInstance.destroy()
    mapInstance = null
  }
})

watch(() => route.params.id, async (newId) => {
  if (newId) {
    stopPolling()
    if (mapInstance) {
      mapInstance.destroy()
      mapInstance = null
    }
    mapLoaded.value = false
    await fetchTaskDetail()
    await fetchTrack()
    await initMap()
    startPolling()
  }
})
</script>

<template>
  <div class="delivery-track-container" v-loading="loading">
    <el-card shadow="never">
      <template #header>
        <div class="card-header">
          <span>配送轨迹</span>
          <el-button @click="goBack">返回列表</el-button>
        </div>
      </template>

      <template v-if="taskDetail">
        <el-descriptions :column="3" border class="mb20">
          <el-descriptions-item label="配送编号">{{ taskDetail.deliveryNo }}</el-descriptions-item>
          <el-descriptions-item label="订单编号">{{ taskDetail.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="配送状态">
            <el-tag :type="statusTagType(taskDetail.deliveryStatus)">{{ statusText(taskDetail.deliveryStatus) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="配送员">{{ taskDetail.deliveryPersonName }}</el-descriptions-item>
          <el-descriptions-item label="客户">{{ taskDetail.customerName }}</el-descriptions-item>
          <el-descriptions-item label="客户电话">{{ taskDetail.customerPhone }}</el-descriptions-item>
          <el-descriptions-item label="配送地址" :span="3">{{ taskDetail.deliveryAddress }}</el-descriptions-item>
          <el-descriptions-item label="取货时间">{{ taskDetail.pickupTime || '-' }}</el-descriptions-item>
          <el-descriptions-item label="送达时间">{{ taskDetail.deliveryTime || '-' }}</el-descriptions-item>
          <el-descriptions-item label="期望送达">{{ taskDetail.expectedDeliveryTime || '-' }}</el-descriptions-item>
        </el-descriptions>
      </template>

      <el-divider content-position="left">实时位置与轨迹</el-divider>

      <div class="live-bar">
        <div class="live-bar__status">
          <el-tag :type="taskDetail ? statusTagType(taskDetail.deliveryStatus) : 'info'">
            {{ taskDetail ? statusText(taskDetail.deliveryStatus) : '-' }}
          </el-tag>
        </div>
        <div class="live-bar__stats">
          <span>已行驶：<b>{{ traveledKm.toFixed(2) }}</b> km</span>
          <span>剩余：<b>{{ remainingKm.toFixed(2) }}</b> km</span>
          <span>规划全程：<b>{{ totalKm.toFixed(2) }}</b> km</span>
          <span>进度：<b>{{ progressPercent.toFixed(0) }}%</b></span>
          <el-button size="small" link type="primary" @click="reloadMap">重新加载地图</el-button>
        </div>
      </div>

      <div class="track-map-wrap">
        <div ref="mapContainer" class="track-map"></div>
        <div v-if="mapLoading" class="map-overlay">地图加载中...</div>
        <div v-else-if="mapFailed" class="map-overlay map-overlay--error">
          <span>地图加载失败，请检查网络后重试</span>
          <el-button size="small" type="primary" @click="reloadMap">重新加载</el-button>
        </div>
      </div>

      <div class="live-info">
        <span>当前位置：{{ lastPositionText }}</span>
        <span>最近上报：{{ lastUpdateTime }}</span>
      </div>

      <div class="map-legend">
        <span class="legend-item"><span class="dot start"></span> 取货点</span>
        <span class="legend-item"><span class="dot end"></span> 配送终点</span>
        <span class="legend-item"><span class="dot current"></span> 配送员当前位置</span>
        <span class="legend-item"><span class="line traveled"></span> 已走过路径</span>
        <span class="legend-item"><span class="line planned"></span> 规划路线</span>
      </div>

      <el-divider content-position="left">轨迹记录（{{ trackList.length }}）</el-divider>
      <el-timeline v-if="trackList.length > 0">
        <el-timeline-item
          v-for="track in reversedTracks"
          :key="track.id"
          :timestamp="track.recordTime"
          placement="top"
        >
          <p class="track-address">{{ track.address || '配送途中' }}</p>
          <p class="coordinates">
            经度 {{ Number(track.longitude).toFixed(5) }}，纬度 {{ Number(track.latitude).toFixed(5) }}
          </p>
        </el-timeline-item>
      </el-timeline>
      <el-empty v-else description="暂无轨迹数据" />
    </el-card>
  </div>
</template>

<style scoped lang="scss">
.delivery-track-container {
  .card-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    span { font-size: 16px; font-weight: 600; }
  }
  .mb20 { margin-bottom: 20px; }
  .coordinates { color: #909399; font-size: 12px; margin-top: 4px; }
  .track-address { margin: 0; font-size: 13px; }

  .live-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 12px;
    margin-bottom: 12px;

    &__status {
      display: flex;
      align-items: center;
      gap: 10px;
    }

    &__stats {
      display: flex;
      gap: 18px;
      font-size: 13px;
      color: #606266;

      b { color: #16a34a; }
    }
  }

  .track-map {
    width: 100%;
    height: 420px;
    border: 1px solid #e4e7ed;
    border-radius: 4px;
    margin-bottom: 12px;
  }

  .track-map-wrap {
    position: relative;
    margin-bottom: 12px;
    .track-map { margin-bottom: 0; }
  }

  .map-overlay {
    position: absolute;
    inset: 0;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 10px;
    background: rgba(255, 255, 255, 0.86);
    color: #606266;
    font-size: 13px;
    border-radius: 4px;
    z-index: 20;
    &--error { color: #f56c6c; }
  }

  .live-info {
    display: flex;
    gap: 24px;
    font-size: 13px;
    color: #606266;
    margin-bottom: 8px;
  }

  .map-legend {
    display: flex;
    flex-wrap: wrap;
    gap: 20px;
    margin: 12px 0 20px;
    font-size: 13px;
    color: #606266;

    .legend-item {
      display: flex;
      align-items: center;
      gap: 8px;
    }

    .dot {
      width: 12px;
      height: 12px;
      border-radius: 50%;

      &.start { background: #67C23A; }
      &.end { background: #16A34A; }
      &.current { background: #2563eb; box-shadow: 0 0 0 3px rgba(37,99,235,0.2); }
    }

    .line {
      width: 26px;
      height: 4px;
      border-radius: 2px;

      &.traveled { background: #16a34a; }
      &.planned {
        background: transparent;
        border-top: 2px dashed #94a3b8;
        height: 0;
      }
    }
  }
}
</style>
