package com.prefab.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 开始配送请求（可选携带地图规划好的路线坐标点）
 */
@Data
@Schema(description = "开始配送请求")
public class StartDeliveryRequest {

    @Schema(description = "按行驶顺序排列的路线坐标点")
    private List<RoutePoint> routePoints;
}
