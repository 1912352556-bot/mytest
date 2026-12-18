<template>
  <div class="m-page">
    <van-nav-bar title="订单详情" left-arrow :border="false" fixed placeholder @click-left="goBack" />

    <van-loading v-if="loading" class="m-detail__loading" vertical>加载中...</van-loading>

    <template v-else-if="order">
      <!-- 状态卡 -->
      <div class="m-detail__status" :class="statusCardClass">
        <div class="m-detail__status-text">{{ ORDER_STATUS_TEXT[order.orderStatus] || '未知状态' }}</div>
        <div class="m-detail__status-sub">
          <template v-if="order.orderStatus === 3">
            已于 {{ formatTime(order.actualDeliveryTime, true) }} 送达
          </template>
          <template v-else-if="order.orderStatus === 4">
            订单已取消{{ order.remark ? `：${order.remark}` : '' }}
          </template>
          <template v-else>
            期望 {{ formatTime(order.expectedDeliveryTime, true) }} 送达
            <span v-if="expectedHint(order.expectedDeliveryTime)">
              · {{ expectedHint(order.expectedDeliveryTime) }}
            </span>
          </template>
        </div>
      </div>

      <van-steps
        v-if="order.orderStatus !== 4"
        :active="stepActive"
        active-color="#16a34a"
        class="m-card"
      >
        <van-step>待接单</van-step>
        <van-step>配送中</van-step>
        <van-step>已送达</van-step>
      </van-steps>

      <!-- 配送实时位置 -->
      <div v-if="deliveryInfo && showLiveMap" class="m-card">
        <div class="m-card__head">
          <span class="m-title">配送实时位置</span>
          <span class="m-tag" :class="DELIVERY_STATUS_CLASS[deliveryInfo.deliveryStatus]">
            {{ DELIVERY_STATUS_TEXT[deliveryInfo.deliveryStatus] || '未知' }}
          </span>
        </div>
        <div class="m-detail__row">
          <span class="m-muted">配送员</span>
          <span>{{ deliveryInfo.deliveryPersonName || '-' }}</span>
        </div>
        <div v-if="liveLatestText !== '-'" class="m-detail__row">
          <span class="m-muted">当前位置</span>
          <span>{{ liveLatestText }}</span>
        </div>
        <div ref="mobileLiveMapEl" class="m-live-map"></div>
      </div>

      <!-- 商品明细 -->
      <div class="m-card">
        <div class="m-card__head">
          <span class="m-title">商品清单</span>
          <span class="m-muted">{{ items.length }} 种</span>
        </div>
        <div v-for="item in items" :key="item.id" class="m-detail__item">
          <span class="m-ellipsis">{{ item.dishName || `商品#${item.dishId}` }}</span>
          <span class="m-muted">×{{ item.quantity }}</span>
          <span class="m-price">{{ Number(item.subtotal).toFixed(2) }}</span>
        </div>
        <div class="m-detail__total">
          <span>合计</span>
          <span class="m-price">{{ Number(order.totalAmount).toFixed(2) }}</span>
        </div>
      </div>

      <!-- 配送信息 -->
      <div class="m-card">
        <div class="m-card__head">
          <span class="m-title">配送信息</span>
        </div>
        <div class="m-detail__row"><span class="m-muted">订单编号</span><span>{{ order.orderNo }}</span></div>
        <div class="m-detail__row"><span class="m-muted">下单时间</span><span>{{ formatTime(order.createTime, true) }}</span></div>
        <div class="m-detail__row"><span class="m-muted">期望送达</span><span>{{ formatTime(order.expectedDeliveryTime, true) }}</span></div>
        <div v-if="order.actualDeliveryTime" class="m-detail__row">
          <span class="m-muted">实际送达</span><span>{{ formatTime(order.actualDeliveryTime, true) }}</span>
        </div>
        <div class="m-detail__row"><span class="m-muted">配送区域</span><span>{{ order.deliveryArea }}</span></div>
        <div class="m-detail__row"><span class="m-muted">配送地址</span><span class="m-detail__addr">{{ order.deliveryAddress }}</span></div>
        <div v-if="hasLocation" class="m-detail__row">
          <span class="m-muted">地图位置</span>
          <span class="m-detail__map-link" @click="openMap">
            <van-icon name="location-o" /> 查看地图选点
          </span>
        </div>
        <div class="m-detail__row"><span class="m-muted">联系人</span><span>{{ order.customerName }} {{ order.customerPhone }}</span></div>
        <div v-if="order.remark" class="m-detail__row"><span class="m-muted">备注</span><span>{{ order.remark }}</span></div>
      </div>

      <div v-if="canCancel" class="m-detail__actions">
        <van-button round block plain type="warning" @click="cancel">取消订单</van-button>
      </div>
    </template>

    <van-empty v-else description="订单不存在或无权查看" />
  </div>
</template>

<script setup lang="ts">
/**
 * 客户：订单详情
 */
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog, showToast } from 'vant'
import { cancelMyOrder, getMyOrderDelivery, getMyOrderDetail } from '@/api/mobile'
import {
  DELIVERY_STATUS_CLASS,
  DELIVERY_STATUS_TEXT,
  ORDER_STATUS_TEXT,
  expectedHint,
  formatTime
} from '@/utils/mobileStatus'
import { buildRouteForTask, resolveTaskDestination } from '@/utils/routePlanner'

const route = useRoute()
const router = useRouter()

const loading = ref(true)
const order = ref<Order | null>(null)

const items = computed<OrderItem[]>(() => (order.value?.orderItems || []) as OrderItem[])

const stepActive = computed(() => {
  const status = order.value?.orderStatus
  if (status === 2) return 1
  if (status === 3) return 2
  return 0
})

const statusCardClass = computed(() => {
  const status = order.value?.orderStatus
  if (status === 3) return 'm-detail__status--done'
  if (status === 4) return 'm-detail__status--cancel'
  if (status === 2) return 'm-detail__status--run'
  return ''
})

const canCancel = computed(() => {
  const status = order.value?.orderStatus
  return status === 0 || status === 1
})

/* 下单时是否在地图上选过点 */
const hasLocation = computed(
  () => order.value?.longitude != null && order.value?.latitude != null
)

/* 打开高德地图查看配送位置 */
const openMap = () => {
  const current = order.value
  if (!current || current.longitude == null || current.latitude == null) {
    return
  }
  const name = encodeURIComponent(current.deliveryAddress || '配送地址')
  window.open(
    `https://uri.amap.com/marker?position=${current.longitude},${current.latitude}&name=${name}&coordinate=gaode&callnative=1&src=prefab-mobile`,
    '_blank'
  )
}

const loadDetail = async () => {
  loading.value = true
  try {
    const res = await getMyOrderDetail(String(route.params.id))
    order.value = res.data.data
  } catch (error) {
    order.value = null
  } finally {
    loading.value = false
  }
  await loadMobileDelivery()
}

/* ==================== 配送实时位置 ==================== */
interface MobileOrderDelivery {
  taskId: string
  deliveryNo?: string
  deliveryStatus: number
  deliveryPersonName?: string
  pickupTime?: string
  deliveryTime?: string
  deliveryAddress?: string
  longitude?: number
  latitude?: number
  orderStatus?: number
  tracks: DeliveryTrack[]
}

const deliveryInfo = ref<MobileOrderDelivery | null>(null)
const liveTracks = ref<DeliveryTrack[]>([])
const mobileLiveMapEl = ref<HTMLElement>()
const liveLatestText = ref('-')

let mobileMap: any = null
let mobilePlannedLine: any = null
let mobileTraveledLine: any = null
let mobileCurrentMarker: any = null
let mobileStartMarker: any = null
let mobileEndMarker: any = null
let mobilePollTimer: ReturnType<typeof setInterval> | null = null
let mobilePollBusy = false
let mobileMapInitializing = false

const showLiveMap = computed(
  () => !!deliveryInfo.value && (deliveryInfo.value.deliveryStatus >= 1 || liveTracks.value.length > 0)
)

const liveMarkerHtml = (text: string, color: string) => `<div style="
  width: 26px; height: 26px; background: ${color};
  border-radius: 50% 50% 50% 0; transform: rotate(-45deg);
  display: flex; align-items: center; justify-content: center;
  border: 2px solid #fff; box-shadow: 0 2px 6px rgba(0,0,0,0.3);
"><span style="color: #fff; font-size: 11px; font-weight: 700; transform: rotate(45deg);">${text}</span></div>`

const liveCurrentMarkerHtml = `<div style="
  width: 22px; height: 22px; border-radius: 50%; background: #2563eb;
  border: 3px solid #fff; display: flex; align-items: center; justify-content: center;
  color: #fff; font-size: 10px; font-weight: 700;
  box-shadow: 0 0 0 4px rgba(37,99,235,0.25), 0 2px 6px rgba(0,0,0,0.35);
">车</div>`

const refreshDetailSilent = async () => {
  try {
    const res = await getMyOrderDetail(String(route.params.id))
    order.value = res.data.data
  } catch (e) {
    /* ignore */
  }
}

const updateMobileMap = () => {
  const pts = liveTracks.value.map(
    (t) => [Number(t.longitude), Number(t.latitude)] as [number, number]
  )
  if (mobileMap && pts.length >= 2) {
    const path = pts.map((p) => new AMap.LngLat(p[0], p[1]))
    if (!mobileTraveledLine) {
      mobileTraveledLine = new AMap.Polyline({
        path,
        strokeColor: '#16a34a',
        strokeWeight: 5,
        strokeOpacity: 0.9,
        lineJoin: 'round',
        lineCap: 'round',
        zIndex: 70
      })
      mobileMap.add(mobileTraveledLine)
    } else {
      mobileTraveledLine.setPath(path)
    }
  } else if (mobileTraveledLine && mobileMap) {
    mobileMap.remove(mobileTraveledLine)
    mobileTraveledLine = null
  }

  if (mobileMap && pts.length) {
    const last = pts[pts.length - 1]
    if (!mobileCurrentMarker) {
      mobileCurrentMarker = new AMap.Marker({
        position: new AMap.LngLat(last[0], last[1]),
        content: liveCurrentMarkerHtml,
        anchor: 'center',
        zIndex: 130,
        title: '配送员当前位置'
      })
      mobileMap.add(mobileCurrentMarker)
    } else {
      mobileCurrentMarker.setPosition(new AMap.LngLat(last[0], last[1]))
    }
  } else if (mobileCurrentMarker && mobileMap) {
    mobileMap.remove(mobileCurrentMarker)
    mobileCurrentMarker = null
  }

  if (liveTracks.value.length) {
    const latest = liveTracks.value[liveTracks.value.length - 1]
    liveLatestText.value =
      latest.address ||
      `${Number(latest.longitude).toFixed(5)}, ${Number(latest.latitude).toFixed(5)}`
  } else {
    liveLatestText.value = '-'
  }
}

const ensureMobileMap = async () => {
  if (!showLiveMap.value || mobileMap || mobileMapInitializing) return
  if (!mobileLiveMapEl.value) {
    await nextTick()
    if (!mobileLiveMapEl.value) return
  }
  if (typeof AMap === 'undefined') return
  mobileMapInitializing = true
  try {
    const info = deliveryInfo.value
    if (!info) return
    const dest = await resolveTaskDestination({
      orderId: order.value?.id,
      deliveryAddress: info.deliveryAddress,
      longitude: info.longitude ?? order.value?.longitude,
      latitude: info.latitude ?? order.value?.latitude
    })
    const end: [number, number] = dest ?? [116.397428, 39.90923]
    if (!mobileLiveMapEl.value || mobileMap) return
    mobileMap = new AMap.Map(mobileLiveMapEl.value, {
      zoom: 14,
      center: new AMap.LngLat(end[0], end[1]),
      viewMode: '2D',
      resizeEnable: true
    })
    mobileEndMarker = new AMap.Marker({
      position: new AMap.LngLat(end[0], end[1]),
      content: liveMarkerHtml('终', '#16A34A'),
      anchor: 'bottom-center',
      title: '配送终点'
    })
    mobileMap.add(mobileEndMarker)

    let pts: [number, number][] | null = null
    try {
      const raw = sessionStorage.getItem(`delivery-track-route-${info.taskId}`)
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
      pts = await buildRouteForTask({
        orderId: order.value?.id,
        deliveryNo: info.deliveryNo,
        deliveryAddress: info.deliveryAddress,
        longitude: info.longitude ?? order.value?.longitude,
        latitude: info.latitude ?? order.value?.latitude
      })
    }
    if (pts.length >= 2) {
      mobileStartMarker = new AMap.Marker({
        position: new AMap.LngLat(pts[0][0], pts[0][1]),
        content: liveMarkerHtml('起', '#67C23A'),
        anchor: 'bottom-center',
        title: '取货点'
      })
      mobilePlannedLine = new AMap.Polyline({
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
      mobileMap.add([mobileStartMarker, mobilePlannedLine])
      mobileMap.resize()
      mobileMap.setFitView([mobileStartMarker, mobileEndMarker, mobilePlannedLine])
    }
    updateMobileMap()
  } finally {
    mobileMapInitializing = false
  }
}

const loadMobileDelivery = async () => {
  if (!order.value) return
  try {
    const res = await getMyOrderDelivery(String(order.value.id))
    const data = res.data.data
    deliveryInfo.value = data
    liveTracks.value = data?.tracks || []
    updateMobileMap()
    if (showLiveMap.value) {
      await ensureMobileMap()
    }
    if (data?.orderStatus != null && data.orderStatus !== order.value.orderStatus) {
      await refreshDetailSilent()
    }
  } catch (e) {
    /* ignore */
  }
}

const pollMobileDelivery = async () => {
  if (mobilePollBusy || !order.value) return
  mobilePollBusy = true
  try {
    await loadMobileDelivery()
  } finally {
    mobilePollBusy = false
  }
}

const startMobilePolling = () => {
  stopMobilePolling()
  mobilePollTimer = setInterval(() => {
    pollMobileDelivery()
  }, 2000)
}

const stopMobilePolling = () => {
  if (mobilePollTimer) {
    clearInterval(mobilePollTimer)
    mobilePollTimer = null
  }
}

const destroyMobileMap = () => {
  if (mobileMap) {
    mobileMap.destroy()
    mobileMap = null
  }
  mobilePlannedLine = null
  mobileTraveledLine = null
  mobileCurrentMarker = null
  mobileStartMarker = null
  mobileEndMarker = null
}

const cancel = async () => {
  if (!order.value) return
  try {
    await showConfirmDialog({
      title: '取消订单',
      message: '确认取消该订单吗？取消后库存会自动补回。',
      confirmButtonText: '确认取消'
    })
  } catch (e) {
    return
  }
  try {
    await cancelMyOrder(order.value.id, '客户在移动端取消')
    showToast('订单已取消')
    loadDetail()
  } catch (error) {
    /* 错误已统一提示 */
  }
}

const goBack = () => {
  if (window.history.length > 1) {
    router.back()
  } else {
    router.replace('/m/customer/orders')
  }
}

onMounted(() => {
  loadDetail().then(() => startMobilePolling())
})

onUnmounted(() => {
  stopMobilePolling()
  destroyMobileMap()
})
</script>

<style scoped>
.m-detail__loading {
  padding: 60px 0;
}

.m-detail__status {
  border-radius: 14px;
  padding: 16px;
  color: #fff;
  background: linear-gradient(135deg, #22c55e, #16a34a);
  margin-bottom: 10px;
}

.m-detail__status--run {
  background: linear-gradient(135deg, #3b82f6, #2563eb);
}

.m-detail__status--done {
  background: linear-gradient(135deg, #16a34a, #0f5132);
}

.m-detail__status--cancel {
  background: linear-gradient(135deg, #a1a1aa, #71717a);
}

.m-detail__status-text {
  font-size: 20px;
  font-weight: 700;
}

.m-detail__status-sub {
  margin-top: 6px;
  font-size: 12px;
  opacity: 0.92;
}

.m-detail__item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 0;
  font-size: 13px;
  color: #2c3b32;
}

.m-detail__item span:first-child {
  flex: 1;
  min-width: 0;
}

.m-detail__total {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed #eaf4ee;
  font-size: 13px;
}

.m-detail__row {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  font-size: 13px;
  padding: 5px 0;
}

.m-detail__row > span:last-child {
  text-align: right;
  color: #2c3b32;
  flex: 1;
}

.m-detail__addr {
  word-break: break-all;
}

.m-detail__map-link {
  color: #16a34a;
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

.m-live-map {
  width: 100%;
  height: 220px;
  border-radius: 10px;
  overflow: hidden;
  margin-top: 8px;
}

.m-detail__actions {
  margin-top: 16px;
  padding-bottom: 64px;
}
</style>
