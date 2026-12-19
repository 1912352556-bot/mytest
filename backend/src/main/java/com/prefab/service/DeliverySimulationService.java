package com.prefab.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.prefab.dto.RoutePoint;
import com.prefab.entity.DeliveryPerson;
import com.prefab.entity.DeliveryTask;
import com.prefab.entity.DeliveryTrack;
import com.prefab.entity.Order;
import com.prefab.entity.ScheduleTask;
import com.prefab.mapper.DeliveryPersonMapper;
import com.prefab.mapper.DeliveryTaskMapper;
import com.prefab.mapper.DeliveryTrackMapper;
import com.prefab.mapper.OrderMapper;
import com.prefab.mapper.ScheduleTaskMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 配送位置模拟服务（服务端后台运行）
 *
 * <p>开始配送后自动启动：沿地图规划的路线以 60 km/h 的速度推进，
 * 每 2 秒把当前位置写入 t_delivery_track；到达终点后自动把配送任务、订单、调度任务标记为完成，
 * 并更新配送员的任务数。前端只读取轨迹，不参与推进，以免刷新页面/关闭页面影响进度。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeliverySimulationService {

    /** 行驶速度：60 公里/小时 */
    private static final double SPEED_KMH = 60.0;
    /** 位置刷新间隔 */
    private static final long TICK_MS = 2000L;

    private final DeliveryTaskMapper deliveryTaskMapper;
    private final OrderMapper orderMapper;
    private final ScheduleTaskMapper scheduleTaskMapper;
    private final DeliveryPersonMapper deliveryPersonMapper;
    private final DeliveryTrackMapper deliveryTrackMapper;

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4, r -> {
        Thread t = new Thread(r, "delivery-sim");
        t.setDaemon(true);
        return t;
    });

    private final Map<Long, ScheduledFuture<?>> futures = new ConcurrentHashMap<>();
    private final Map<Long, SimState> states = new ConcurrentHashMap<>();

    /** 应用启动时恢复仍在配送中的任务 */
    @PostConstruct
    public void resumeRunning() {
        List<DeliveryTask> tasks = deliveryTaskMapper.selectList(new LambdaQueryWrapper<DeliveryTask>()
                .eq(DeliveryTask::getDeliveryStatus, 1));
        for (DeliveryTask task : tasks) {
            try {
                start(task.getId(), null);
            } catch (Exception e) {
                log.error("恢复配送任务 {} 位置推进失败", task.getId(), e);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        futures.values().forEach(f -> f.cancel(false));
        futures.clear();
        states.clear();
        scheduler.shutdownNow();
    }

    /**
     * 开始/重新开始位置推进
     *
     * @param taskId      配送任务ID（任务状态必须为 1-配送中）
     * @param routePoints 地图规划的路线点（按行驶顺序）；为空时按起点/终点直线兜底
     */
    public void start(Long taskId, List<RoutePoint> routePoints) {
        stop(taskId);
        DeliveryTask task = deliveryTaskMapper.selectById(taskId);
        if (task == null || !Integer.valueOf(1).equals(task.getDeliveryStatus())) {
            return;
        }
        Order order = orderMapper.selectById(task.getOrderId());

        List<double[]> pts = new ArrayList<>();
        if (routePoints != null) {
            for (RoutePoint rp : routePoints) {
                if (rp != null && rp.getLongitude() != null && rp.getLatitude() != null) {
                    pts.add(new double[]{rp.getLongitude().doubleValue(), rp.getLatitude().doubleValue()});
                }
            }
        }
        DeliveryTrack lastTrack = latestTrack(taskId);
        if (pts.size() < 2) {
            pts.clear();
            /* 只有没拿到地图路线时才需要客户坐标来兜底 */
            if (order == null || order.getLongitude() == null || order.getLatitude() == null) {
                log.warn("配送任务 {} 缺少客户坐标且未提供路线，无法启动位置推进", taskId);
                return;
            }
            double endLng = order.getLongitude().doubleValue();
            double endLat = order.getLatitude().doubleValue();
            if (lastTrack != null && lastTrack.getLongitude() != null && lastTrack.getLatitude() != null) {
                pts.add(new double[]{lastTrack.getLongitude().doubleValue(), lastTrack.getLatitude().doubleValue()});
            } else {
                String seed = task.getOrderId() != null ? String.valueOf(task.getOrderId()) : String.valueOf(task.getDeliveryNo());
                pts.add(generateFixedStart(endLng, endLat, seed));
            }
            pts.add(new double[]{endLng, endLat});
        }

        SimState state = new SimState(pts);
        if (lastTrack != null && lastTrack.getLongitude() != null && lastTrack.getLatitude() != null) {
            state.progressKm = state.distanceAlong(lastTrack.getLongitude().doubleValue(), lastTrack.getLatitude().doubleValue());
        }
        state.lastTickMs = System.currentTimeMillis();

        if (state.totalKm <= 0 || state.progressKm >= state.totalKm - 1e-9) {
            completeTask(taskId);
            return;
        }

        states.put(taskId, state);
        ScheduledFuture<?> future = scheduler.scheduleWithFixedDelay(
                () -> tick(taskId), TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
        futures.put(taskId, future);
        log.info("配送任务 {} 开始位置推进：全程 {} km，按 {} km/h 预计 {} 秒到达",
                taskId, Math.round(state.totalKm * 100) / 100.0, SPEED_KMH,
                Math.round(state.totalKm / SPEED_KMH * 3600));
    }

    /** 停止位置推进（任务被手动完成、取消、异常时调用） */
    public void stop(Long taskId) {
        if (taskId == null) {
            return;
        }
        ScheduledFuture<?> f = futures.remove(taskId);
        if (f != null) {
            f.cancel(false);
        }
        states.remove(taskId);
    }

    private void tick(Long taskId) {
        try {
            DeliveryTask task = deliveryTaskMapper.selectById(taskId);
            if (task == null || !Integer.valueOf(1).equals(task.getDeliveryStatus())) {
                stop(taskId);
                return;
            }
            SimState state = states.get(taskId);
            if (state == null) {
                stop(taskId);
                return;
            }
            long now = System.currentTimeMillis();
            double dtSec = (now - state.lastTickMs) / 1000.0;
            state.lastTickMs = now;
            if (dtSec <= 0) {
                return;
            }
            if (dtSec > 60) {
                /* 防止线程长时间挂起后一次跳太远 */
                dtSec = TICK_MS / 1000.0;
            }
            state.progressKm = Math.min(state.totalKm, state.progressKm + SPEED_KMH / 3600.0 * dtSec);
            double[] pos = state.pointAt(state.progressKm);

            DeliveryTrack track = new DeliveryTrack();
            track.setDeliveryTaskId(taskId);
            track.setLongitude(BigDecimal.valueOf(round6(pos[0])));
            track.setLatitude(BigDecimal.valueOf(round6(pos[1])));
            track.setRecordTime(LocalDateTime.now());
            deliveryTrackMapper.insert(track);

            if (state.progressKm >= state.totalKm - 1e-9) {
                completeTask(taskId);
            }
        } catch (Exception e) {
            log.error("配送任务 {} 位置推进异常", taskId, e);
        }
    }

    /** 到达终点：自动完成配送，同步订单、调度任务、配送员 */
    private void completeTask(Long taskId) {
        stop(taskId);
        DeliveryTask task = deliveryTaskMapper.selectById(taskId);
        if (task == null || !Integer.valueOf(1).equals(task.getDeliveryStatus())) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        task.setDeliveryStatus(2);
        task.setDeliveryTime(now);
        deliveryTaskMapper.updateById(task);

        Order order = orderMapper.selectById(task.getOrderId());
        if (order != null) {
            order.setOrderStatus(3);
            order.setActualDeliveryTime(now);
            orderMapper.updateById(order);
        }
        ScheduleTask scheduleTask = scheduleTaskMapper.selectById(task.getScheduleTaskId());
        if (scheduleTask != null) {
            scheduleTask.setTaskStatus(3);
            scheduleTaskMapper.updateById(scheduleTask);
        }
        DeliveryPerson person = deliveryPersonMapper.selectById(task.getDeliveryPersonId());
        if (person != null) {
            int count = person.getCurrentTaskCount() == null ? 0 : person.getCurrentTaskCount();
            person.setCurrentTaskCount(Math.max(0, count - 1));
            person.setTotalDeliveryCount((person.getTotalDeliveryCount() == null ? 0 : person.getTotalDeliveryCount()) + 1);
            if (person.getCurrentTaskCount() == 0) {
                person.setStatus(0);
            }
            deliveryPersonMapper.updateById(person);
        }
        log.info("配送任务 {} 已到达目的地，自动完成配送", taskId);
    }

    private DeliveryTrack latestTrack(Long taskId) {
        List<DeliveryTrack> list = deliveryTrackMapper.selectList(new LambdaQueryWrapper<DeliveryTrack>()
                .eq(DeliveryTrack::getDeliveryTaskId, taskId)
                .orderByDesc(DeliveryTrack::getRecordTime)
                .orderByDesc(DeliveryTrack::getId)
                .last("limit 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    private static double round6(double v) {
        return Math.round(v * 1e6) / 1e6;
    }

    /**
     * 生成固定起点（与前端 track 页 generateFixedStart 算法一致：按订单ID/配送单号确定 1-5 公里外的起点）
     */
    private double[] generateFixedStart(double endLng, double endLat, String seed) {
        int hash = 0;
        for (int i = 0; i < seed.length(); i++) {
            hash = ((hash << 5) - hash) + seed.charAt(i);
        }
        long seedNum = Math.abs((long) hash);
        double distanceKm = 1 + (seedNum % 400) / 100.0;
        double angle = seedNum % 360;
        double earthRadius = 6371;
        double radLat = Math.toRadians(endLat);
        double radLng = Math.toRadians(endLng);
        double radAngle = Math.toRadians(angle);
        double radDistance = distanceKm / earthRadius;
        double startLat = Math.asin(Math.sin(radLat) * Math.cos(radDistance)
                + Math.cos(radLat) * Math.sin(radDistance) * Math.cos(radAngle));
        double startLng = radLng + Math.atan2(
                Math.sin(radAngle) * Math.sin(radDistance) * Math.cos(radLat),
                Math.cos(radDistance) - Math.sin(radLat) * Math.sin(startLat));
        return new double[]{round6(Math.toDegrees(startLng)), round6(Math.toDegrees(startLat))};
    }

    /** 单条任务的路线与进度状态 */
    private static class SimState {
        private final double[][] pts;
        private final double[] cumDist;
        private final double totalKm;
        private double progressKm = 0;
        private long lastTickMs;

        SimState(List<double[]> points) {
            this.pts = new double[points.size()][];
            this.cumDist = new double[points.size()];
            for (int i = 0; i < points.size(); i++) {
                this.pts[i] = points.get(i);
            }
            this.cumDist[0] = 0;
            for (int i = 1; i < pts.length; i++) {
                cumDist[i] = cumDist[i - 1] + distanceKm(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1]);
            }
            this.totalKm = cumDist[pts.length - 1];
        }

        double[] pointAt(double dist) {
            if (pts.length == 0) {
                return new double[]{0, 0};
            }
            if (dist <= 0) {
                return pts[0];
            }
            if (dist >= totalKm) {
                return pts[pts.length - 1];
            }
            int idx = 1;
            while (idx < cumDist.length && cumDist[idx] < dist) {
                idx++;
            }
            double d0 = cumDist[idx - 1];
            double d1 = cumDist[idx];
            double ratio = d1 > d0 ? (dist - d0) / (d1 - d0) : 0;
            double[] p0 = pts[idx - 1];
            double[] p1 = pts[idx];
            return new double[]{
                    p0[0] + (p1[0] - p0[0]) * ratio,
                    p0[1] + (p1[1] - p0[1]) * ratio
            };
        }

        double distanceAlong(double lng, double lat) {
            double bestDist = Double.MAX_VALUE;
            double bestCum = 0;
            for (int i = 0; i < pts.length; i++) {
                double d = distanceKm(lng, lat, pts[i][0], pts[i][1]);
                if (d < bestDist) {
                    bestDist = d;
                    bestCum = cumDist[i];
                }
            }
            return bestCum;
        }

        static double distanceKm(double lng1, double lat1, double lng2, double lat2) {
            double r = 6371.0;
            double dLat = Math.toRadians(lat2 - lat1);
            double dLng = Math.toRadians(lng2 - lng1);
            double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                    + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                    * Math.sin(dLng / 2) * Math.sin(dLng / 2);
            double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
            return r * c;
        }
    }
}
