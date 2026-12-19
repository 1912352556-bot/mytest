package com.prefab.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.prefab.common.PageResult;
import com.prefab.common.Result;
import com.prefab.dto.StartDeliveryRequest;
import com.prefab.entity.*;
import com.prefab.mapper.*;
import com.prefab.service.DeliverySimulationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 配送管理控制器
 */
@Tag(name = "配送管理")
@RestController
@RequestMapping("/delivery")
@RequiredArgsConstructor
public class DeliveryController {

    private final DeliveryTaskMapper deliveryTaskMapper;
    private final DeliveryPersonMapper deliveryPersonMapper;
    private final OrderMapper orderMapper;
    private final ScheduleTaskMapper scheduleTaskMapper;
    private final OrderItemMapper orderItemMapper;
    private final InventoryMapper inventoryMapper;
    private final DishMapper dishMapper;
    private final InventoryRecordMapper inventoryRecordMapper;
    private final DeliveryTrackMapper deliveryTrackMapper;
    private final DeliverySimulationService deliverySimulationService;

    // ==================== 配送人员 ====================

    @Operation(summary = "获取配送人员列表")
    @GetMapping("/person/list")
    public Result<PageResult<DeliveryPerson>> listPersons(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "10") Integer pageSize,
            @RequestParam(required = false) String personName,
            @RequestParam(required = false) Integer status,
            HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        Page<DeliveryPerson> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<DeliveryPerson> wrapper = new LambdaQueryWrapper<>();
        wrapper.like(StringUtils.hasText(personName), DeliveryPerson::getPersonName, personName)
               .eq(status != null, DeliveryPerson::getStatus, status)
               .orderByDesc(DeliveryPerson::getCreateTime);
        Page<DeliveryPerson> result = deliveryPersonMapper.selectPage(page, wrapper);
        return Result.success(new PageResult<>(result.getRecords(), result.getTotal(), result.getCurrent(), result.getSize()));
    }

    @Operation(summary = "获取配送人员详情")
    @GetMapping("/person/{id}")
    public Result<DeliveryPerson> getPersonDetail(@PathVariable Long id, HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        DeliveryPerson person = deliveryPersonMapper.selectById(id);
        return Result.success(person);
    }

    @Operation(summary = "新增配送人员")
    @PostMapping("/person")
    public Result<Void> addPerson(@RequestBody DeliveryPerson person, HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        person.setStatus(0); // 空闲
        deliveryPersonMapper.insert(person);
        return Result.success();
    }

    @Operation(summary = "更新配送人员")
    @PutMapping("/person")
    public Result<Void> updatePerson(@RequestBody DeliveryPerson person, HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        deliveryPersonMapper.updateById(person);
        return Result.success();
    }

    @Operation(summary = "删除配送人员")
    @DeleteMapping("/person/{id}")
    public Result<Void> deletePerson(@PathVariable Long id, HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        deliveryPersonMapper.deleteById(id);
        return Result.success();
    }

    @Operation(summary = "修改配送人员状态")
    @PutMapping("/person/{id}/status/{status}")
    public Result<Void> updatePersonStatus(@PathVariable Long id, @PathVariable Integer status, HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        DeliveryPerson person = deliveryPersonMapper.selectById(id);
        if (person != null) {
            person.setStatus(status);
            deliveryPersonMapper.updateById(person);
        }
        return Result.success();
    }

    @Operation(summary = "获取空闲配送人员")
    @GetMapping("/person/idle")
    public Result<List<DeliveryPerson>> getIdlePersons(HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        LambdaQueryWrapper<DeliveryPerson> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(DeliveryPerson::getStatus, 0);
        List<DeliveryPerson> persons = deliveryPersonMapper.selectList(wrapper);
        return Result.success(persons);
    }

    // ==================== 配送任务 ====================

    @Operation(summary = "获取配送任务列表")
    @GetMapping("/task/list")
    public Result<PageResult<DeliveryTask>> listTasks(
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "10") Integer pageSize,
            @RequestParam(required = false) Integer deliveryStatus,
            @RequestParam(required = false) Long deliveryPersonId,
            @RequestParam(required = false) Long orderId,
            @RequestParam(required = false) String deliveryNo,
            @RequestParam(required = false) String orderNo,
            HttpServletRequest request) {
        Integer role = currentRole(request);
        if (role == null) {
            return Result.fail("未登录");
        }
        if (role == 2) {
            /* 配送员只能看自己账号的配送任务，忽略前端传入的 deliveryPersonId */
            DeliveryPerson me = currentPerson(request);
            if (me == null) {
                return Result.success(new PageResult<>(new ArrayList<>(), 0L, (long) pageNum, (long) pageSize));
            }
            deliveryPersonId = me.getId();
        } else if (role != 0 && role != 1) {
            return Result.fail("无权访问该功能");
        }
        /* 配送编号 / 订单编号精确查询 */
        Long filterOrderId = orderId;
        if (StringUtils.hasText(orderNo)) {
            Order matchedOrder = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                    .eq(Order::getOrderNo, orderNo.trim())
                    .last("limit 1"));
            if (matchedOrder == null) {
                return Result.success(new PageResult<>(new ArrayList<>(), 0L, (long) pageNum, (long) pageSize));
            }
            filterOrderId = matchedOrder.getId();
        }
        Page<DeliveryTask> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<DeliveryTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(deliveryStatus != null, DeliveryTask::getDeliveryStatus, deliveryStatus)
               .eq(deliveryPersonId != null, DeliveryTask::getDeliveryPersonId, deliveryPersonId)
               .eq(filterOrderId != null, DeliveryTask::getOrderId, filterOrderId)
               .eq(StringUtils.hasText(deliveryNo), DeliveryTask::getDeliveryNo, deliveryNo == null ? null : deliveryNo.trim())
               .orderByDesc(DeliveryTask::getCreateTime);
        Page<DeliveryTask> result = deliveryTaskMapper.selectPage(page, wrapper);
        
        // 关联查询订单编号、配送员姓名等信息
        result.getRecords().forEach(task -> {
            if (task.getOrderId() != null) {
                Order order = orderMapper.selectById(task.getOrderId());
                if (order != null) {
                    task.setOrderNo(order.getOrderNo());
                    task.setCustomerName(order.getCustomerName());
                    task.setCustomerPhone(order.getCustomerPhone());
                    task.setExpectedDeliveryTime(order.getExpectedDeliveryTime());
                    task.setOrderStatus(order.getOrderStatus());
                    task.setTotalAmount(order.getTotalAmount());
                    task.setLongitude(order.getLongitude());
                    task.setLatitude(order.getLatitude());
                }
            }
            if (task.getDeliveryPersonId() != null) {
                DeliveryPerson person = deliveryPersonMapper.selectById(task.getDeliveryPersonId());
                if (person != null) {
                    task.setDeliveryPersonName(person.getPersonName());
                }
            }
        });
        
        return Result.success(new PageResult<>(result.getRecords(), result.getTotal(), result.getCurrent(), result.getSize()));
    }

    @Operation(summary = "获取配送任务详情")
    @GetMapping("/task/{id}")
    public Result<DeliveryTask> getTaskDetail(@PathVariable Long id, HttpServletRequest request) {
        DeliveryTask task = deliveryTaskMapper.selectById(id);
        if (task == null) {
            return Result.fail("配送任务不存在");
        }
        String denied = taskAccessError(task, request);
        if (denied != null) {
            return Result.fail(denied);
        }
        
        // 关联查询订单编号、配送员姓名等信息
        if (task != null) {
            if (task.getOrderId() != null) {
                Order order = orderMapper.selectById(task.getOrderId());
                if (order != null) {
                    task.setOrderNo(order.getOrderNo());
                    task.setCustomerName(order.getCustomerName());
                    task.setCustomerPhone(order.getCustomerPhone());
                    task.setExpectedDeliveryTime(order.getExpectedDeliveryTime());
                    task.setOrderStatus(order.getOrderStatus());
                    task.setTotalAmount(order.getTotalAmount());
                    task.setLongitude(order.getLongitude());
                    task.setLatitude(order.getLatitude());
                }
            }
            if (task.getDeliveryPersonId() != null) {
                DeliveryPerson person = deliveryPersonMapper.selectById(task.getDeliveryPersonId());
                if (person != null) {
                    task.setDeliveryPersonName(person.getPersonName());
                }
            }
        }
        
        return Result.success(task);
    }

    @Operation(summary = "创建配送任务")
    @PostMapping("/task")
    public Result<DeliveryTask> createTask(@RequestBody DeliveryTask task, HttpServletRequest request) {
        String denied = staffDenied(request);
        if (denied != null) {
            return Result.fail(denied);
        }
        task.setDeliveryStatus(0); // 待取货
        deliveryTaskMapper.insert(task);
        return Result.success(task);
    }

    @Operation(summary = "开始配送")
    @PutMapping("/task/{id}/start")
    public Result<Void> startDelivery(@PathVariable Long id,
                                      @RequestBody(required = false) StartDeliveryRequest request,
                                      HttpServletRequest httpRequest) {
        DeliveryTask task = deliveryTaskMapper.selectById(id);
        if (task == null) {
            return Result.fail("配送任务不存在");
        }
        String denied = taskAccessError(task, httpRequest);
        if (denied != null) {
            return Result.fail(denied);
        }
        if (Integer.valueOf(2).equals(task.getDeliveryStatus())) {
            return Result.fail("任务已送达");
        }
        if (task != null) {
            task.setDeliveryStatus(1); // 配送中
            task.setPickupTime(LocalDateTime.now()); // 设置取货时间
            deliveryTaskMapper.updateById(task);
            
            // 同步更新订单状态
            Order order = orderMapper.selectById(task.getOrderId());
            if (order != null) {
                order.setOrderStatus(2); // 配送中
                orderMapper.updateById(order);
            }
            
            // 同步更新调度任务状态
            ScheduleTask scheduleTask = scheduleTaskMapper.selectById(task.getScheduleTaskId());
            if (scheduleTask != null) {
                scheduleTask.setTaskStatus(2); // 执行中
                scheduleTaskMapper.updateById(scheduleTask);
            }
        }
        /* 自动出发：服务端按地图路线以 60km/h 推进位置，到达后自动完成 */
        deliverySimulationService.start(id, request != null ? request.getRoutePoints() : null);
        return Result.success();
    }

    @Operation(summary = "完成配送")
    @PutMapping("/task/complete")
    @Transactional(rollbackFor = Exception.class)
    public Result<Void> completeDelivery(@RequestBody CompleteRequest request, HttpServletRequest httpRequest) {
        DeliveryTask task = deliveryTaskMapper.selectById(request.getDeliveryTaskId());
        if (task == null) {
            return Result.fail("配送任务不存在");
        }
        String denied = taskAccessError(task, httpRequest);
        if (denied != null) {
            return Result.fail(denied);
        }
        deliverySimulationService.stop(task.getId());
        
        // 1. 更新配送任务状态
        task.setDeliveryStatus(2); // 已送达
        task.setDeliveryTime(LocalDateTime.now()); // 设置送达时间
        deliveryTaskMapper.updateById(task);
        
        // 2. 更新订单状态
        Order order = orderMapper.selectById(task.getOrderId());
        if (order != null) {
            order.setOrderStatus(3); // 已完成
            order.setActualDeliveryTime(LocalDateTime.now());
            orderMapper.updateById(order);
        }
        
        // 3. 更新调度任务状态
        ScheduleTask scheduleTask = scheduleTaskMapper.selectById(task.getScheduleTaskId());
        if (scheduleTask != null) {
            scheduleTask.setTaskStatus(3); // 已完成
            scheduleTaskMapper.updateById(scheduleTask);
        }
        
        // 4. 更新配送员任务数量和状态
        DeliveryPerson person = deliveryPersonMapper.selectById(task.getDeliveryPersonId());
        if (person != null) {
            int currentCount = person.getCurrentTaskCount() != null ? person.getCurrentTaskCount() : 0;
            person.setCurrentTaskCount(Math.max(0, currentCount - 1)); // 任务数-1
            person.setTotalDeliveryCount((person.getTotalDeliveryCount() != null ? person.getTotalDeliveryCount() : 0) + 1); // 总配送次数+1
            
            if (person.getCurrentTaskCount() == 0) {
                person.setStatus(0); // 空闲
            }
            deliveryPersonMapper.updateById(person);
        }
        
        return Result.success();
    }

    @Operation(summary = "异常上报")
    @PutMapping("/task/{id}/exception")
    public Result<Void> reportException(@PathVariable Long id, @RequestBody(required = false) Object data, HttpServletRequest request) {
        DeliveryTask task = deliveryTaskMapper.selectById(id);
        if (task == null) {
            return Result.fail("配送任务不存在");
        }
        String denied = taskAccessError(task, request);
        if (denied != null) {
            return Result.fail(denied);
        }
        task.setDeliveryStatus(3); // 异常
        deliveryTaskMapper.updateById(task);
        deliverySimulationService.stop(task.getId());
        return Result.success();
    }

    @Operation(summary = "获取配送轨迹（按记录时间升序）")
    @GetMapping("/task/{taskId}/track")
    public Result<List<DeliveryTrack>> getDeliveryTrack(@PathVariable Long taskId, HttpServletRequest request) {
        DeliveryTask task = deliveryTaskMapper.selectById(taskId);
        if (task == null) {
            return Result.fail("配送任务不存在");
        }
        String denied = taskAccessError(task, request);
        if (denied != null) {
            return Result.fail(denied);
        }
        List<DeliveryTrack> tracks = deliveryTrackMapper.selectList(new LambdaQueryWrapper<DeliveryTrack>()
                .eq(DeliveryTrack::getDeliveryTaskId, taskId)
                .orderByAsc(DeliveryTrack::getRecordTime)
                .orderByAsc(DeliveryTrack::getId));
        return Result.success(tracks);
    }

    @Operation(summary = "上报配送位置")
    @PostMapping("/task/location")
    public Result<Void> reportLocation(@RequestBody ReportLocationRequest request, HttpServletRequest httpRequest) {
        if (request == null || request.getTaskId() == null
                || request.getLongitude() == null || request.getLatitude() == null) {
            return Result.fail("位置参数不完整");
        }
        DeliveryTask task = deliveryTaskMapper.selectById(request.getTaskId());
        if (task == null) {
            return Result.fail("配送任务不存在");
        }
        String denied = taskAccessError(task, httpRequest);
        if (denied != null) {
            return Result.fail(denied);
        }
        if (Integer.valueOf(2).equals(task.getDeliveryStatus())) {
            return Result.fail("任务已送达，不能继续上报位置");
        }
        if (Integer.valueOf(3).equals(task.getDeliveryStatus())) {
            return Result.fail("任务已异常，不能上报位置");
        }
        DeliveryTrack track = new DeliveryTrack();
        track.setDeliveryTaskId(request.getTaskId());
        track.setLongitude(request.getLongitude());
        track.setLatitude(request.getLatitude());
        track.setAddress(request.getAddress());
        track.setRecordTime(LocalDateTime.now());
        deliveryTrackMapper.insert(track);
        return Result.success();
    }

    // ==================== 权限辅助 ====================

    private Long currentUserId(HttpServletRequest request) {
        Object value = request.getAttribute("userId");
        return value == null ? null : Long.valueOf(value.toString());
    }

    private Integer currentRole(HttpServletRequest request) {
        Object value = request.getAttribute("role");
        return value == null ? null : Integer.valueOf(value.toString());
    }

    /** 当前登录配送员账号对应的配送员档案 */
    private DeliveryPerson currentPerson(HttpServletRequest request) {
        Long userId = currentUserId(request);
        if (userId == null) {
            return null;
        }
        List<DeliveryPerson> list = deliveryPersonMapper.selectList(new LambdaQueryWrapper<DeliveryPerson>()
                .eq(DeliveryPerson::getUserId, userId)
                .last("limit 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /** 只有管理员/调度员可以访问的接口（配送人员管理、创建任务等） */
    private String staffDenied(HttpServletRequest request) {
        Integer role = currentRole(request);
        if (role != null && (role == 0 || role == 1)) {
            return null;
        }
        return "无权访问该功能";
    }

    /** 配送任务访问校验：管理员/调度员可看全部，配送员只能看/操作自己账号的任务 */
    private String taskAccessError(DeliveryTask task, HttpServletRequest request) {
        Integer role = currentRole(request);
        if (role == null) {
            return "未登录";
        }
        if (role == 0 || role == 1) {
            return null;
        }
        if (role == 2) {
            DeliveryPerson me = currentPerson(request);
            if (me == null || task == null || !Objects.equals(task.getDeliveryPersonId(), me.getId())) {
                return "无权查看或操作该配送任务";
            }
            return null;
        }
        return "无权访问该功能";
    }
    
    // 内部类
    @lombok.Data
    static class CompleteRequest {
        private Long deliveryTaskId;
    }

    @lombok.Data
    static class ReportLocationRequest {
        private Long taskId;
        private java.math.BigDecimal longitude;
        private java.math.BigDecimal latitude;
        private String address;
    }
}
