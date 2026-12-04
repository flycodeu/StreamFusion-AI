package com.streamfusion.platform.camera.group.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CameraGroupHistoryMapper {
    enum Subject {
        DEVICE,
        GROUP
    }

    record Link(long subjectId, Long targetId) {}

    @Insert(
            "INSERT INTO camera_group_history(subject_kind,subject_id,target_id,effective_at) VALUES(#{kind},#{id},#{target},#{at})")
    void append(Subject kind, long id, Long target, LocalDateTime at);

    @Select(
            "SELECT subject_id, target_id FROM camera_group_history WHERE subject_kind=#{kind} AND subject_id=#{id} AND effective_at<=#{at} ORDER BY effective_at DESC,id DESC LIMIT 1")
    Link at(Subject kind, long id, LocalDateTime at);
}
