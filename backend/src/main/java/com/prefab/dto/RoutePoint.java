package com.prefab.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 路线坐标点（开始配送时由前端地图规划传入）
 */
@Data
@Schema(description = "路线坐标点")
public class RoutePoint {

    @Schema(description = "经度")
    private BigDecimal longitude;

    @Schema(description = "纬度")
    private BigDecimal latitude;
}
