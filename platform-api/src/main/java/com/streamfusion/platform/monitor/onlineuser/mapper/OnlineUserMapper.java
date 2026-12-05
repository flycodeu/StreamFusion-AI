package com.streamfusion.platform.monitor.onlineuser.mapper;

import java.time.LocalDateTime;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface OnlineUserMapper {
    long countAllOnline(@Param("now") LocalDateTime now);

    long countOnline(
            @Param("now") LocalDateTime now,
            @Param("keywordPattern") String keywordPattern,
            @Param("sourceIpPattern") String sourceIpPattern,
            @Param("regionType") String regionType);

    List<OnlineUserRow> selectOnlinePage(
            @Param("now") LocalDateTime now,
            @Param("keywordPattern") String keywordPattern,
            @Param("sourceIpPattern") String sourceIpPattern,
            @Param("regionType") String regionType,
            @Param("offset") long offset,
            @Param("limit") int limit);

    @Getter
    @Setter
    class OnlineUserRow {
        private Long recordId;
        private Long userId;
        private String username;
        private String nickname;
        private Long userVersion;
        private String sourceIp;
        private String regionType;
        private String region;
        private String browser;
        private String os;
        private LocalDateTime loginAt;
        private LocalDateTime lastActivityAt;
    }
}
