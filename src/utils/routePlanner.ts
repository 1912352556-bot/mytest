/**
 * 地图路线规划工具（高德地图 JS SDK）
 *
 * 开始配送前用 AMap.Driving 规划驾车路线，把路线点传给后端做位置推进，
 * 保证页面上的规划路线、已走路径与后端推进的路线一致。
 */

export interface RouteTaskInfo {
  orderId?: string | number
  deliveryNo?: string
  deliveryAddress?: string
  longitude?: number | string | null
  latitude?: number | string | null
}

/** 计算两点之间距离（公里） */
export const calculateDistanceKm = (lng1: number, lat1: number, lng2: number, lat2: number): number => {
  const R = 6371
  const dLat = ((lat2 - lat1) * Math.PI) / 180
  const dLng = ((lng2 - lng1) * Math.PI) / 180
  const a =
    Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos((lat1 * Math.PI) / 180) * Math.cos((lat2 * Math.PI) / 180) *
    Math.sin(dLng / 2) * Math.sin(dLng / 2)
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
  return R * c
}

/**
 * 生成固定起点：以订单ID/配送单号作为种子，在终点 1-5 公里外确定一个起点
 */
export const generateFixedStart = (endLng: number, endLat: number, seed: string): [number, number] => {
  let hash = 0
  for (let i = 0; i < seed.length; i++) {
    const char = seed.charCodeAt(i)
    hash = ((hash << 5) - hash) + char
    hash = hash & hash
  }
  const seedNum = Math.abs(hash)
  const distanceKm = 1 + (seedNum % 400) / 100
  const angle = seedNum % 360
  const earthRadius = 6371
  const radLat = (endLat * Math.PI) / 180
  const radLng = (endLng * Math.PI) / 180
  const radAngle = (angle * Math.PI) / 180
  const radDistance = distanceKm / earthRadius
  const startLat = Math.asin(
    Math.sin(radLat) * Math.cos(radDistance) +
    Math.cos(radLat) * Math.sin(radDistance) * Math.cos(radAngle)
  )
  const startLng = radLng + Math.atan2(
    Math.sin(radAngle) * Math.sin(radDistance) * Math.cos(radLat),
    Math.cos(radDistance) - Math.sin(radLat) * Math.sin(startLat)
  )
  return [
    parseFloat(((startLng * 180) / Math.PI).toFixed(6)),
    parseFloat(((startLat * 180) / Math.PI).toFixed(6))
  ]
}

/** 地址 → 坐标（失败返回 null） */
export const geocodeAddress = (address: string): Promise<[number, number] | null> => {
  return new Promise((resolve) => {
    if (!address || typeof AMap === 'undefined') {
      resolve(null)
      return
    }
    let settled = false
    const done = (val: [number, number] | null) => {
      if (settled) return
      settled = true
      resolve(val)
    }
    const timer = setTimeout(() => done(null), 6000)
    AMap.plugin('AMap.Geocoder', () => {
      try {
        const geocoder = new AMap.Geocoder()
        geocoder.getLocation(address, (status: string, result: any) => {
          clearTimeout(timer)
          if (status === 'complete' && result.geocodes?.length > 0) {
            const location = result.geocodes[0].location
            done([location.getLng(), location.getLat()])
          } else {
            done(null)
          }
        })
      } catch (e) {
        clearTimeout(timer)
        done(null)
      }
    })
  })
}

/** 解析任务终点坐标：优先使用订单选点坐标，没有则按地址地理编码 */
export const resolveTaskDestination = async (task: RouteTaskInfo): Promise<[number, number] | null> => {
  if (task.longitude != null && task.latitude != null
      && !Number.isNaN(Number(task.longitude)) && !Number.isNaN(Number(task.latitude))) {
    return [Number(task.longitude), Number(task.latitude)]
  }
  if (task.deliveryAddress) {
    return geocodeAddress(task.deliveryAddress)
  }
  return null
}

/** 驾车路线规划，返回按行驶顺序排列的路线点（失败返回直线兜底） */
export const planDrivingRoute = (
  start: [number, number],
  end: [number, number]
): Promise<[number, number][]> => {
  return new Promise((resolve) => {
    let settled = false
    const done = (pts: [number, number][]) => {
      if (settled) return
      settled = true
      resolve(pts)
    }
    const fallback = () => done([start, end])
    if (typeof AMap === 'undefined') {
      fallback()
      return
    }
    const timer = setTimeout(fallback, 8000)
    AMap.plugin('AMap.Driving', () => {
      try {
        const driving = new AMap.Driving({ hideMarkers: true, showTraffic: false })
        driving.search(
          new AMap.LngLat(start[0], start[1]),
          new AMap.LngLat(end[0], end[1]),
          { waypoints: [] },
          (status: string, result: any) => {
            clearTimeout(timer)
            if (status === 'complete' && result.routes?.length > 0) {
              const route = result.routes[0]
              const pts: [number, number][] = []
              const pushPoint = (p: any) => {
                const lng = typeof p.getLng === 'function' ? p.getLng() : (p.lng ?? p[0])
                const lat = typeof p.getLat === 'function' ? p.getLat() : (p.lat ?? p[1])
                if (typeof lng !== 'number' || typeof lat !== 'number') return
                const last = pts[pts.length - 1]
                if (last && Math.abs(last[0] - lng) < 1e-9 && Math.abs(last[1] - lat) < 1e-9) return
                pts.push([lng, lat])
              }
              if (route.steps?.length) {
                route.steps.forEach((step: any) => (step.path || []).forEach(pushPoint))
              } else if (route.path) {
                route.path.forEach(pushPoint)
              }
              if (pts.length >= 2) {
                done(pts)
                return
              }
            }
            fallback()
          }
        )
      } catch (e) {
        clearTimeout(timer)
        fallback()
      }
    })
  })
}

/** 根据任务信息规划完整路线（起点到终点） */
export const buildRouteForTask = async (task: RouteTaskInfo): Promise<[number, number][]> => {
  const dest = await resolveTaskDestination(task)
  const end: [number, number] = dest ?? [116.397428, 39.90923]
  const seed = task.orderId != null ? String(task.orderId) : (task.deliveryNo || 'default')
  const start = generateFixedStart(end[0], end[1], seed)
  return planDrivingRoute(start, end)
}
