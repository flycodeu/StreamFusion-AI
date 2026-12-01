package com.streamfusion.platform.system.access.query;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.security.ModuleRegistry;
import com.streamfusion.platform.system.menu.mapper.MenuMapper;
import com.streamfusion.platform.system.menu.pojo.entity.MenuEntity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class AccessPageCatalog {
    private final MenuMapper menus;
    private final ModuleRegistry modules;

    Map<Long, AccessQueryViews.PageInfo> byId() {
        List<MenuEntity> all =
                menus.selectList(
                        new LambdaQueryWrapper<MenuEntity>()
                                .select(
                                        MenuEntity::getId,
                                        MenuEntity::getParentId,
                                        MenuEntity::getName,
                                        MenuEntity::getType,
                                        MenuEntity::getPath,
                                        MenuEntity::getModuleKey,
                                        MenuEntity::getEnabled,
                                        MenuEntity::getVisible)
                                .orderByAsc(MenuEntity::getId)
                                .last("LIMIT 1001"));
        if (all.size() > 1000) throw BusinessException.error(ErrorCode.CONFLICT);
        Map<Long, MenuEntity> byId =
                all.stream().collect(Collectors.toMap(MenuEntity::getId, Function.identity()));
        Map<Long, AccessQueryViews.PageInfo> result = new HashMap<>();
        for (MenuEntity page : all) {
            if (!"PAGE".equals(page.getType())) continue;
            List<AccessQueryViews.Blocker> reasons = new ArrayList<>();
            List<String> names = new ArrayList<>();
            Set<Long> visited = new HashSet<>();
            boolean visible = true;
            MenuEntity cursor = page;
            while (cursor != null) {
                if (!visited.add(cursor.getId())
                        || visited.size() > 5
                        || (cursor != page && !"DIRECTORY".equals(cursor.getType()))) {
                    reasons.add(
                            new AccessQueryViews.Blocker(
                                    "INVALID_MENU_TREE", page.getId().toString(), page.getName()));
                    break;
                }
                names.add(cursor.getName());
                visible &= Boolean.TRUE.equals(cursor.getVisible());
                if (!Boolean.TRUE.equals(cursor.getEnabled()))
                    reasons.add(
                            new AccessQueryViews.Blocker(
                                    cursor == page ? "PAGE_DISABLED" : "ANCESTOR_DISABLED",
                                    cursor.getId().toString(),
                                    cursor.getName()));
                if (cursor.getParentId() == null) break;
                MenuEntity parent = byId.get(cursor.getParentId());
                if (parent == null)
                    reasons.add(
                            new AccessQueryViews.Blocker(
                                    "INVALID_MENU_TREE", cursor.getParentId().toString(), "缺失目录"));
                cursor = parent;
            }
            boolean chainEnabled = reasons.isEmpty();
            boolean registered = modules.contains(page.getModuleKey());
            if (!registered)
                reasons.add(
                        new AccessQueryViews.Blocker(
                                "MODULE_UNREGISTERED",
                                page.getId().toString(),
                                page.getModuleKey()));
            Collections.reverse(names);
            result.put(
                    page.getId(),
                    new AccessQueryViews.PageInfo(
                            page.getId().toString(),
                            page.getName(),
                            page.getPath(),
                            String.join(" / ", names),
                            page.getModuleKey(),
                            Boolean.TRUE.equals(page.getEnabled()),
                            chainEnabled,
                            visible,
                            registered,
                            List.copyOf(reasons)));
        }
        return result;
    }

    AccessQueryViews.PageInfo require(long id) {
        var page = byId().get(id);
        if (page == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return page;
    }
}
