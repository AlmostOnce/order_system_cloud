package com.hbue.ordering.ai.controller;

import com.hbue.ordering.common.response.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 服务存活探测接口。
 *
 * <p>只返回服务运行状态，不访问数据库、Redis 或模型，供网关、容器编排和本地联调
 * 快速确认进程已启动；安全配置对该路径匿名放行。模型与配额是否可用应通过实际
 * 业务探测验证，不能用这个接口的 200 代表模型链路已通。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@RestController
@RequestMapping("/ai")
public class AiPingController {

    /**
     * 返回服务存活信息。
     *
     * @return 固定运行状态文本
     */
    @GetMapping("/ping")
    public ApiResponse<String> ping() {
        return ApiResponse.success("ai service is running!");
    }
}
