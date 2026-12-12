package com.streamfusion.platform.common.exception;

import com.streamfusion.platform.common.exception.details.CameraReferenceDetails;
import com.streamfusion.platform.common.exception.details.SessionEndedDetails;
import com.streamfusion.platform.common.exception.details.ValidationDetails;

/** Stable, safe errors shared by the HTTP and security boundaries. */
public enum ErrorCode {
    VALIDATION_ERROR(400, "请检查请求参数", ValidationDetails.class),
    UNAUTHORIZED(401, "请先登录"),
    SESSION_REPLACED(401, "您的账号已在其他位置登录", SessionEndedDetails.class),
    SESSION_FORCED_LOGOUT(401, "管理员已将您的账号强制登出", SessionEndedDetails.class),
    LOGIN_FAILED(401, "账号或密码错误，或暂时无法登录"),
    CAPTCHA_INVALID(400, "验证码错误或已失效，请刷新后重试"),
    IP_BLOCKED(403, "当前IP已被限制访问，请联系管理员解除"),
    PASSWORD_CHANGE_REQUIRED(403, "请先修改密码"),
    CURRENT_PASSWORD_INVALID(400, "原密码不正确"),
    USERNAME_TAKEN(409, "账号已被使用"),
    PROTECTED_ACCOUNT(403, "此账号不能通过用户管理修改"),
    BOOTSTRAP_UNAVAILABLE(409, "当前数据库不允许首次管理员初始化"),
    INITIAL_PASSWORD_UNAVAILABLE(503, "初始密码配置缺失或不符合规则，请联系运维"),
    FORBIDDEN(403, "无权执行此操作"),
    CSRF_INVALID(403, "请求凭证已失效，请刷新后重试"),
    NOT_FOUND(404, "请求的资源不存在"),
    METHOD_NOT_ALLOWED(405, "请求方法不支持"),
    NOT_ACCEPTABLE(406, "响应格式不支持"),
    CONFLICT(409, "操作与当前状态冲突"),
    SCENARIO_IN_USE(409, "场景仍有引用，可停用并保留现有记录"),
    CATEGORY_IN_USE(409, "分类仍被场景使用，请先调整这些场景的分类"),
    CAMERA_REFERENCED(409, "相机资源仍被引用，请先解除关联", CameraReferenceDetails.class),
    CAMERA_PLATFORM_TLS_FAILED(502, "平台 HTTPS 证书未受信任或主机名不匹配，请检查后端可信 CA 证书配置，或核对协议与端口"),
    CAMERA_PLATFORM_TIMEOUT(504, "连接视频平台超时，请检查平台地址、协议与服务端口（海康 ISC 常用 442/443）"),
    CAMERA_PLATFORM_UNREACHABLE(502, "无法连接视频平台，请检查网络连通性、平台地址与服务端口"),
    CAMERA_PLATFORM_AUTH_FAILED(409, "平台认证失败，请核对 AppKey、AppSecret 及平台接口权限"),
    CAMERA_PLATFORM_REJECTED(502, "视频平台拒绝了目录请求，请核对 AppKey、AppSecret、服务器时间同步与接口权限"),
    CAMERA_PLATFORM_NETWORK_BLOCKED(409, "平台地址未在允许接入的网段或域名策略内，请联系管理员检查相机网络策略"),
    CAMERA_PLATFORM_PROTOCOL_ERROR(502, "视频平台返回了无法识别的目录响应，请核对平台地址、端口和协议版本"),
    STORAGE_SCOPE_OVERLAP(409, "纳管范围重叠，请调整Bucket或前缀"),
    STORAGE_CHECK_REQUIRED(409, "请先按当前配置完成存储检查"),
    STORAGE_DELETE_UNSUPPORTED(409, "此存储尚无经过验证的原子删除保护，清理保持只读"),
    STORAGE_TASK_BUSY(409, "此实例已有任务，请查看任务记录"),
    STORAGE_PLAN_STALE(409, "清理计划已过期或配置已变化，请重新预览"),
    STORAGE_OBJECT_CHANGED(409, "文件已变化，请刷新后重新选择"),
    STORAGE_FILE_EXISTS(409, "同名文件已存在，请重命名后上传"),
    STORAGE_UPSTREAM_ERROR(502, "存储访问失败，请查看任务原因和接入配置"),
    STORAGE_RANGE_INVALID(416, "不支持此文件范围，请重新打开文件"),
    VERSION_CONFLICT(409, "数据已更新，请刷新后重试"),
    VERSION_EXHAUSTED(409, "版本计数已达上限，请联系管理员维护，不能自动重置"),
    PRECONDITION_FAILED(412, "数据版本已变化，请刷新后重试"),
    PAYLOAD_TOO_LARGE(413, "请求内容过大"),
    UNSUPPORTED_MEDIA_TYPE(415, "请求格式不支持"),
    PRECONDITION_REQUIRED(428, "缺少数据版本"),
    RATE_LIMITED(429, "请求过于频繁，请稍后重试"),
    INTERNAL_ERROR(500, "服务内部错误，请提供请求标识以便排查"),
    DEPENDENCY_UNAVAILABLE(503, "依赖服务暂不可用，请稍后重试"),
    TASK_PREVIEW_NOT_RUNNING(409, "任务当前未在运行，请启动任务后重试"),
    TASK_PREVIEW_DISABLED(409, "此任务的带框预览已关闭"),
    TASK_PREVIEW_NODE_NOT_CONFIGURED(503, "执行节点尚未配置平台带框预览连接，请联系运维"),
    TASK_PREVIEW_NODE_UNAVAILABLE(503, "无法打开节点检测画面，请检查节点、FFmpeg 和 ZLM"),
    HTTP_ERROR(400, "请求被拒绝");

    private final int httpStatus;
    private final String message;
    private final Class<?> detailsType;

    ErrorCode(int httpStatus, String message) {
        this(httpStatus, message, null);
    }

    ErrorCode(int httpStatus, String message, Class<?> detailsType) {
        this.httpStatus = httpStatus;
        this.message = message;
        this.detailsType = detailsType;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String message() {
        return message;
    }

    public void validateDetails(Object details) {
        if (details != null && (detailsType == null || details.getClass() != detailsType)) {
            throw new IllegalArgumentException("Unsupported error details");
        }
    }

    public static ErrorCode fromStatus(int status) {
        // Several business errors share a status; the default must not depend on enum order.
        return switch (status) {
            case 400, 422 -> VALIDATION_ERROR;
            case 401 -> UNAUTHORIZED;
            case 403 -> FORBIDDEN;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 406 -> NOT_ACCEPTABLE;
            case 409 -> CONFLICT;
            case 412 -> PRECONDITION_FAILED;
            case 413 -> PAYLOAD_TOO_LARGE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            case 428 -> PRECONDITION_REQUIRED;
            case 429 -> RATE_LIMITED;
            case 503 -> DEPENDENCY_UNAVAILABLE;
            default -> status >= 500 ? INTERNAL_ERROR : HTTP_ERROR;
        };
    }
}
