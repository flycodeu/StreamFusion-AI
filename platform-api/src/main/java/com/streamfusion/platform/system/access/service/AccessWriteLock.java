package com.streamfusion.platform.system.access.service;

import com.streamfusion.platform.system.access.mapper.AccessMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Serializes writes that must recheck privileges in the caller's transaction. */
@Component
@RequiredArgsConstructor
public class AccessWriteLock {
    private final AccessMapper access;

    public boolean acquire() {
        return access.lockSuperAdminRole() != null;
    }
}
