package com.streamfusion.platform.algorithm.task.service;

import com.streamfusion.platform.algorithm.task.mapper.TaskListMapper.CameraOption;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskEditDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskPublishDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskQueryDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskDetailVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskNodeOptionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskOperationReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskOperationVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskPageVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskPublishedVersionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskResultVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskRunVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskScenarioOptionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskValidationVo;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;

public interface TaskService {
    enum CameraOptionKind {
        GROUP,
        CAMERA
    }

    PageResultVo<CameraOption> cameraOptions(
            CameraOptionKind kind, String parentId, String keyword, PageQueryDto page);

    TaskPageVo list(TaskQueryDto filter);

    List<TaskScenarioOptionVo> scenes(String keyword, int page, int size);

    List<TaskNodeOptionVo> nodes();

    TaskDetailVo get(long id);

    TaskValidationVo validate(long id);

    List<TaskPublishedVersionVo> versions(long id);

    List<TaskRunVo> runs(long id);

    TaskOperationVo operation(UUID key);

    PageResultVo<TaskResultVo> results(Long id, int page, int size);

    ResponseEntity<byte[]> resultImage(UUID eventId);

    TaskOperationReceiptVo create(UUID key, TaskConfigDto draft, AuditContextDto context);

    TaskOperationReceiptVo edit(long id, UUID key, TaskEditDto edit, AuditContextDto context);

    TaskOperationReceiptVo publish(
            long id, UUID key, TaskPublishDto input, AuditContextDto context);

    TaskOperationReceiptVo start(long id, UUID key, String version, AuditContextDto context);

    TaskOperationReceiptVo stop(long id, UUID key, String version, AuditContextDto context);

    TaskOperationReceiptVo delete(long id, UUID key, String version, AuditContextDto context);
}
