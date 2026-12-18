<script setup lang="ts">
/**
 * 订单详情页面
 */
import { ref, onMounted, computed, watch, nextTick, onUnmounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getOrderDetail, cancelOrder } from '@/api/order'
import { getDeliveryTaskList, getDeliveryTrack } from '@/api/delivery'
import { buildRouteForTask, resolveTaskDestination } from '@/utils/routePlanner'

const router = useRouter()
const route = useRoute()

/* 加载状态 */
const loading = ref(false)

/* 订单详情数据 */
const orderDetail = ref<Order | null>(null)

/* 订单ID */
const orderId = computed(() => route.params.id as string)

/* 状态标签类型 */
const statusTagType = (status: number) => {
  const typeMap: Record<number, string> = {
    0: 'warning',
    1: 'primary',
    2: 'info',
    3: 'success',
    4: 'danger'
  }
  return typeMap[status] || 'info'
}

/* 状态文本 */
const statusText = (status: number) => {
  const textMap: Record<number, string> = {
    0: '待调度',
    1: '已调度',
    2: '配送中',
    3: '已完成',
    4: '已取消'
  }
  return textMap[status] || '未知'
}

/* 获取订单详情 */
const fetchOrderDetail = async () => {
  if (!orderId.value) {
    ElMessage.error('订单ID不存在')
    router.push('/order/list')
    return
  }

  loading.value = true
  try {
    const res = await getOrderDetail(orderId.value)
    orderDetail.value = res.data.data
  } catch (error) {
    ElMessage.error('获取订单详情失败')
    console.error('获取订单详情失败:', error)
  } finally {
    loading.value = false
  }
}

/* 静默刷新订单状态（轮询用） */
const refreshOrderSilent = async () => {
  if (!orderId.value) return
  try {
    const res = await getOrderDetail(orderId.value)
    orderDetail.value = res.data.data
  } catch (error) {
    /* ignore */
  }
}

/* 取消订单 */
const handleCancel = async () => {
  if (!orderDetail.value) return

  try {
    await ElMessageBox.confirm('确定要取消该订单吗？', '提示', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning'
    })

    await cancelOrder(orderDetail.value.id)
    ElMessage.success('订单已取消')
    fetchOrderDetail()
  } catch (e) {
    /* 取消操作 */
  }
}

/* 返回列表 */
const goBack = () => {
  router.push('/order/list')
}

/* 去调度 */
const goSchedule = () => {
  router.push('/schedule/pending')
}

/* ==================== 配送实时位置 ==================== */
const deliveryTask = ref<DeliveryTask | null>(null)
const liveTracks = ref<DeliveryTrack[]>([])
const liveMapEl = ref<HTMLElement>()
const liveMapReady = ref(false)
const liveLatestText = ref('-')
const liveLastTime = ref('-')

let liveMap: any = null
let livePlannedLine: any = null
let liveTraveledLine: any = null
let liveCurrentMarker: any = null
let liveStartMarker: any = null
let liveEndMarker: any = null
let liveRoute: [number, number][] = []
let livePollTimer: ReturnType<typeof setInterval> | null = null
let livePollBusy = false
let liveMapInitializing = false
let livePollCount = 0

const liveShowMap = computed(
  () => !!deliveryTask.value && (deliveryTask.value.deliveryStatus >= 1 || liveTracks.value.length > 0)
)

const liveStatusText = (status?: number) => {
  const map: Record<number, string> = { 0: '待取货', 1: '配送中', 2: '已送达', 3: '异常' }
  return status == null ? '-' : (map[status] || '未知')
}

const liveStatusType = (status?: number) => {
  const map: Record<number, string> = { 0: 'warning', 1: 'primary', 2: 'success', 3: 'danger' }
  return status == null ? 'info' : (map[status] || 'info')
}

const liveMarkerHtml = (text: string, color: string) => `<div style="
  width: 28px; height: 28px; background: ${color};
  border-radius: 50% 50% 50% 0; transform: rotate(-45deg);
  display: flex; align-items: center; justify-content: center;
  border: 2px solid #fff; box-shadow: 0 2px 6px rgba(0,0,0,0.3);
"><span style="color: #fff; font-size: 12px; font-weight: 700; transform: rotate(45deg);">${text}</span></div>`

const liveCurrentMarkerHtml = `<div style="
  width: 24px; height: 24px; border-radius: 50%; background: #2563eb;
  border: 3px solid #fff; display: flex; align-items: center; justify-content: center;
  color: #fff; font-size: 11px; font-weight: 700;
  box-shadow: 0 0 0 4px rgba(37,99,235,0.25), 0 2px 6px rgba(0,0,0,0.35);
">车</div>`

const updateLiveMap = () => {
  const pts = liveTracks.value.map(
    (t) => [Number(t.longitude), Number(t.latitude)] as [number, number]
  )
  if (liveMap && pts.length >= 2) {
    const path = pts.map((p) => new AMap.LngLat(p[0], p[1]))
    if (!liveTraveledLine) {
      liveTraveledLine = new AMap.Polyline({
        path,
        strokeColor: '#16a34a',
        strokeWeight: 5,
        strokeOpacity: 0.9,
        lineJoin: 'round',
        lineCap: 'round',
        zIndex: 70
      })
      liveMap.add(liveTraveledLine)
    } else {
      liveTraveledLine.setPath(path)
    }
  } else if (liveTraveledLine && liveMap) {
    liveMap.remove(liveTraveledLine)
    liveTraveledLine = null
  }

  if (liveMap && pts.length) {
    const last = pts[pts.length - 1]
    if (!liveCurrentMarker) {
      liveCurrentMarker = new AMap.Marker({
        position: new AMap.LngLat(last[0], last[1]),
        content: liveCurrentMarkerHtml,
        anchor: 'center',
        zIndex: 130,
        title: '配送员当前位置'
      })
      liveMap.add(liveCurrentMarker)
    } else {
      liveCurrentMarker.setPosition(new AMap.LngLat(last[0], last[1]))
    }
  } else if (liveCurrentMarker && liveMap) {
    liveMap.remove(liveCurrentMarker)
    liveCurrentMarker = null
  }

  if (liveTracks.value.length) {
    const latest = liveTracks.value[liveTracks.value.length - 1]
    liveLatestText.value =
      latest.address ||
      `${Number(latest.longitude).toFixed(5)}, ${Number(latest.latitude).toFixed(5)}`
    liveLastTime.value = latest.recordTime || '-'
  } else {
    liveLatestText.value = '-'
    liveLastTime.value = '-'
  }
}

const ensureLiveMap = async () => {
  if (!liveShowMap.value || liveMap || liveMapInitializing) return
  if (!liveMapEl.value) {
    await nextTick()
    if (!liveMapEl.value) return
  }
  if (typeof AMap === 'undefined') return
  liveMapInitializing = true
  try {
    const task = deliveryTask.value
    const dest = await resolveTaskDestination(task || {})
    const end: [number, number] = dest ?? [116.397428, 39.90923]
    if (!liveMapEl.value || liveMap) return
    liveMap = new AMap.Map(liveMapEl.value, {
      zoom: 14,
      center: new AMap.LngLat(end[0], end[1]),
      viewMode: '2D',
      resizeEnable: true
    })
    liveEndMarker = new AMap.Marker({
      position: new AMap.LngLat(end[0], end[1]),
      content: liveMarkerHtml('终', '#16A34A'),
      anchor: 'bottom-center',
      title: '配送终点'
    })
    liveMap.add(liveEndMarker)

    let pts: [number, number][] | null = null
    if (task) {
      try {
        const raw = sessionStorage.getItem(`delivery-track-route-${task.id}`)
        if (raw) {
          const parsed = JSON.parse(raw)
          if (Array.isArray(parsed) && parsed.length >= 2) {
            pts = parsed.map((p: any) => [Number(p[0]), Number(p[1])] as [number, number])
          }
        }
      } catch (e) {
        /* ignore */
      }
      if (!pts) {
        pts = await buildRouteForTask(task)
      }
      liveRoute = pts
      if (pts.length >= 2) {
        liveStartMarker = new AMap.Marker({
          position: new AMap.LngLat(pts[0][0], pts[0][1]),
          content: liveMarkerHtml('起', '#67C23A'),
          anchor: 'bottom-center',
          title: '取货点'
        })
        livePlannedLine = new AMap.Polyline({
          path: pts.map((p) => new AMap.LngLat(p[0], p[1])),
          strokeColor: '#94a3b8',
          strokeWeight: 4,
          strokeOpacity: 0.9,
          strokeStyle: 'dashed',
          strokeDasharray: [8, 8],
          lineJoin: 'round',
          lineCap: 'round',
          zIndex: 40,
          showDir: false
        })
        liveMap.add([liveStartMarker, livePlannedLine])
        liveMap.resize()
        liveMap.setFitView([liveStartMarker, liveEndMarker, livePlannedLine])
      }
    }
    liveMapReady.value = true
    updateLiveMap()
  } finally {
    liveMapInitializing = false
  }
}

const loadDeliveryLive = async () => {
  if (!orderDetail.value) return
  try {
    const res = await getDeliveryTaskList({
      orderId: String(orderDetail.value.id),
      pageNum: 1,
      pageSize: 5
    })
    const latest = (res.data.data.records || [])[0] || null
    deliveryTask.value = latest
    if (!latest) {
      liveTracks.value = []
      updateLiveMap()
      return
    }
    const trackRes = await getDeliveryTrack(latest.id)
    liveTracks.value = trackRes.data.data || []
    updateLiveMap()
    if (liveShowMap.value) {
      await ensureLiveMap()
    }
  } catch (e) {
    /* ignore */
  }
}

const pollDeliveryLive = async () => {
  if (livePollBusy || !orderDetail.value) return
  livePollBusy = true
  livePollCount++
  try {
    await loadDeliveryLive()
    const ds = deliveryTask.value?.deliveryStatus
    const os = orderDetail.value?.orderStatus ?? -1
    if ((ds === 1 && os < 2) || (ds === 2 && os < 3) || (livePollCount % 3 === 0 && os < 3)) {
      await refreshOrderSilent()
    }
  } finally {
    livePollBusy = false
  }
}

const startLivePolling = () => {
  stopLivePolling()
  livePollTimer = setInterval(() => {
    pollDeliveryLive()
  }, 2000)
}

const stopLivePolling = () => {
  if (livePollTimer) {
    clearInterval(livePollTimer)
    livePollTimer = null
  }
}

const destroyLiveMap = () => {
  if (liveMap) {
    liveMap.destroy()
    liveMap = null
  }
  livePlannedLine = null
  liveTraveledLine = null
  liveCurrentMarker = null
  liveStartMarker = null
  liveEndMarker = null
  liveRoute = []
  liveMapReady.value = false
}

const goTrack = () => {
  if (deliveryTask.value) {
    router.push(`/delivery/track/${deliveryTask.value.id}`)
  }
}

onMounted(async () => {
  await fetchOrderDetail()
  await loadDeliveryLive()
  startLivePolling()
})

onUnmounted(() => {
  stopLivePolling()
  destroyLiveMap()
})

// 监听路由参数变化，当订单ID改变时重新加载数据
watch(
  () => route.params.id,
  async (newId, oldId) => {
    if (newId && newId !== oldId) {
      stopLivePolling()
      destroyLiveMap()
      deliveryTask.value = null
      liveTracks.value = []
      liveLatestText.value = '-'
      liveLastTime.value = '-'
      await fetchOrderDetail()
      await loadDeliveryLive()
      startLivePolling()
    }
  }
)
</script>

<template>
  <div class="order-detail-container" v-loading="loading">
    <el-card shadow="never">
      <template #header>
        <div class="card-header">
          <span>订单详情</span>
          <el-button @click="goBack">返回列表</el-button>
        </div>
      </template>

      <template v-if="orderDetail">
        <!-- 订单状态 -->
        <div class="order-status-bar">
          <div class="status-info">
            <el-tag :type="statusTagType(orderDetail.orderStatus)" size="large">
              {{ statusText(orderDetail.orderStatus) }}
            </el-tag>
            <span class="order-no">订单编号：{{ orderDetail.orderNo }}</span>
          </div>
          <div class="status-actions">
            <el-button
              v-if="orderDetail.orderStatus === 0"
              type="primary"
              @click="goSchedule"
            >
              去调度
            </el-button>
            <el-button
              v-if="orderDetail.orderStatus === 0"
              type="warning"
              @click="handleCancel"
            >
              取消订单
            </el-button>
          </div>
        </div>

        <!-- 基本信息 -->
        <el-divider content-position="left">基本信息</el-divider>
        <el-descriptions :column="2" border>
          <el-descriptions-item label="客户名称">{{ orderDetail.customerName }}</el-descriptions-item>
          <el-descriptions-item label="联系电话">{{ orderDetail.customerPhone }}</el-descriptions-item>
          <el-descriptions-item label="期望配送时间">{{ orderDetail.expectedDeliveryTime }}</el-descriptions-item>
          <el-descriptions-item label="配送地址" :span="2">{{ orderDetail.deliveryAddress }}</el-descriptions-item>
          <el-descriptions-item label="下单时间">{{ orderDetail.createTime }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ orderDetail.updateTime }}</el-descriptions-item>
          <el-descriptions-item v-if="orderDetail.actualDeliveryTime" label="实际配送时间">
            {{ orderDetail.actualDeliveryTime }}
          </el-descriptions-item>
          <el-descriptions-item label="创建人">{{ orderDetail.creatorName }}</el-descriptions-item>
        </el-descriptions>

        <!-- 配送实时位置 -->
        <template v-if="deliveryTask">
          <el-divider content-position="left">配送实时位置</el-divider>
          <div class="live-map-head">
            <el-tag :type="liveStatusType(deliveryTask.deliveryStatus)" size="small">
              {{ liveStatusText(deliveryTask.deliveryStatus) }}
            </el-tag>
            <span>配送员：{{ deliveryTask.deliveryPersonName || '-' }}</span>
            <span v-if="liveShowMap">当前位置：{{ liveLatestText }}</span>
            <span v-if="liveLastTime !== '-'">最近上报：{{ liveLastTime }}</span>
            <el-button type="primary" link @click="goTrack">查看完整轨迹</el-button>
          </div>
          <div v-if="liveShowMap" ref="liveMapEl" class="live-map"></div>
          <div v-else class="live-wait">配送员已接单，等待取货出发</div>
        </template>

        <!-- 订单商品 -->
        <el-divider content-position="left">订单商品</el-divider>
        <el-table :data="orderDetail.orderItems" stripe border>
          <el-table-column type="index" label="序号" width="60" align="center" />
          <el-table-column prop="dishCode" label="商品编码" width="120" />
          <el-table-column prop="dishName" label="商品名称" />
          <el-table-column prop="unitPrice" label="单价" width="100" align="right">
            <template #default="{ row }">¥{{ row.unitPrice.toFixed(2) }}</template>
          </el-table-column>
          <el-table-column prop="quantity" label="数量" width="80" align="center" />
          <el-table-column prop="subtotal" label="小计" width="100" align="right">
            <template #default="{ row }">
              <span class="subtotal">¥{{ row.subtotal.toFixed(2) }}</span>
            </template>
          </el-table-column>
        </el-table>

        <!-- 订单金额 -->
        <div class="order-amount">
          <span>订单总金额：</span>
          <span class="amount">¥{{ orderDetail.totalAmount.toFixed(2) }}</span>
        </div>

        <!-- 订单备注 -->
        <el-divider content-position="left">订单备注</el-divider>
        <div class="order-remark">
          {{ orderDetail.remark || '无' }}
        </div>
      </template>
    </el-card>
  </div>
</template>

<style scoped lang="scss">
.order-detail-container {
  .card-header {
    display: flex;
    justify-content: space-between;
    align-items: center;

    span {
      font-size: 16px;
      font-weight: 600;
    }
  }

  .order-status-bar {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 16px 20px;
    background-color: #f5f7fa;
    border-radius: 8px;
    margin-bottom: 20px;

    .status-info {
      display: flex;
      align-items: center;
      gap: 16px;

      .order-no {
        color: #606266;
        font-size: 14px;
      }
    }

    .status-actions {
      display: flex;
      gap: 10px;
    }
  }

  .live-map-head {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 16px;
    font-size: 13px;
    color: #606266;
    margin-bottom: 10px;
  }

  .live-map {
    width: 100%;
    height: 360px;
    border: 1px solid #e4e7ed;
    border-radius: 6px;
    overflow: hidden;
  }

  .live-wait {
    padding: 16px;
    background: #f5f7fa;
    border-radius: 6px;
    color: #909399;
    font-size: 13px;
  }

  .subtotal {
    color: #F56C6C;
    font-weight: 600;
  }

  .order-amount {
    margin-top: 16px;
    text-align: right;
    font-size: 16px;

    .amount {
      color: #F56C6C;
      font-size: 24px;
      font-weight: 600;
      margin-left: 8px;
    }
  }

  .order-remark {
    padding: 16px;
    background-color: #f5f7fa;
    border-radius: 8px;
    color: #606266;
    line-height: 1.6;
  }
}
</style>
