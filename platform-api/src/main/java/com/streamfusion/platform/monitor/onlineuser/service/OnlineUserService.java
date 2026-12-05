package com.streamfusion.platform.monitor.onlineuser.service;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.BatchForceLogoutDto;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.OnlineUserQueryDto;
import com.streamfusion.platform.monitor.onlineuser.pojo.vo.BatchForceLogoutResultVo;
import com.streamfusion.platform.monitor.onlineuser.pojo.vo.OnlineUserVo;

public interface OnlineUserService {
    PageResultVo<OnlineUserVo> page(OnlineUserQueryDto query);

    void forceLogout(String userId, String version, AuditContextDto context);

    BatchForceLogoutResultVo batchForceLogout(BatchForceLogoutDto input, AuditContextDto context);
}
