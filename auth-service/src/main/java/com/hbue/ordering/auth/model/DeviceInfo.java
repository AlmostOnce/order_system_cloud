package com.hbue.ordering.auth.model;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Locale;

/**
 * 登录设备的展示信息。
 *
 * <p>只用于管理员判断「这个会话是哪台设备」，不作为安全凭据：设备标签由 User-Agent
 * 推导，可以伪造；真正决定能否下线的是会话 ID 与服务端保存的令牌归属。</p>
 *
 * <p>不引入客户端生成的 deviceId：管理端与业务端版本不一，强推新头会让存量客户端
 * 全部显示「未知设备」。User-Agent 是所有 HTTP 客户端都会带的，先做到可用，
 * 后续需要更精确的设备身份再作为增强。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public record DeviceInfo(String label, String clientIp) {

    /**
     * 未知设备占位值。
     */
    public static final DeviceInfo UNKNOWN = new DeviceInfo("未知设备", null);

    /**
     * 从 HTTP 请求提取设备标签与来源 IP。
     *
     * <p>IP 优先取代理链最左侧的 X-Forwarded-For；没有代理时才用 RemoteAddr。
     * 两者都截断到 45 字符，与审计表的 client_ip 列一致（兼容 IPv6）。</p>
     *
     * @param request 当前登录请求，测试场景可传 null
     * @return 设备信息；无法识别时返回标签为「未知设备」的实例
     */
    public static DeviceInfo from(HttpServletRequest request) {
        if (request == null) {
            return UNKNOWN;
        }
        return new DeviceInfo(label(request.getHeader("User-Agent")), clientIp(request));
    }

    /**
     * 由 User-Agent 推导简短设备标签。
     *
     * <p>只识别主流浏览器与系统族，识别不出时保留原文前 40 字符——至少 admin
     * 能看出是脚本还是某个冷门客户端，而不是一片空白。</p>
     *
     * @param userAgent 浏览器标识，可为 null
     * @return 设备标签
     */
    private static String label(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return "未知设备";
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        String browser;
        if (ua.contains("edg/")) {
            browser = "Edge";
        } else if (ua.contains("chrome/")) {
            browser = "Chrome";
        } else if (ua.contains("firefox/")) {
            browser = "Firefox";
        } else if (ua.contains("safari/")) {
            browser = "Safari";
        } else if (ua.contains("okhttp")) {
            browser = "Android App";
        } else if (ua.contains("cfnetwork")) {
            browser = "iOS App";
        } else if (ua.contains("curl/") || ua.contains("postman")) {
            browser = "脚本/调试工具";
        } else {
            browser = userAgent.trim();
        }

        String os;
        if (ua.contains("windows")) {
            os = "Windows";
        } else if (ua.contains("android")) {
            os = "Android";
        } else if (ua.contains("iphone") || ua.contains("ipad") || ua.contains("ios")) {
            os = "iOS";
        } else if (ua.contains("mac os")) {
            os = "macOS";
        } else if (ua.contains("linux")) {
            os = "Linux";
        } else {
            os = null;
        }

        String label = os == null ? browser : browser + " / " + os;
        return label.length() > 64 ? label.substring(0, 64) : label;
    }

    /**
     * 取来源 IP。
     *
     * @param request 当前请求
     * @return 截断后的 IP，无法取得时为 null
     */
    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = forwarded != null && !forwarded.isBlank()
                ? forwarded.split(",", 2)[0].trim()
                : request.getRemoteAddr();
        if (ip == null || ip.isBlank() || "unknown".equalsIgnoreCase(ip)) {
            return null;
        }
        return ip.length() > 45 ? ip.substring(0, 45) : ip;
    }
}
