package com.streamfusion.platform.algorithm.result.mapper;

import com.streamfusion.platform.algorithm.result.RecognitionResult;
import com.streamfusion.platform.algorithm.result.ResultSearch;
import com.streamfusion.platform.camera.scope.CameraAccessService.Visibility;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RecognitionResultMapper {
    record Option(String id, String name, String parentId) {}

    enum OptionKind {
        GROUP,
        CAMERA,
        TASK,
        NODE,
        REASON
    }

    record ImageRow(
            String annotatedState,
            String evidenceRef,
            Long storageInstanceId,
            String bucket,
            String objectKey,
            Long imageSizeBytes,
            String imageSha256) {}

    List<RecognitionResult> list(
            @Param("visibility") Visibility visibility,
            @Param("f") ResultSearch.Filter f,
            @Param("evidenceTimeoutCutoff") LocalDateTime evidenceTimeoutCutoff,
            @Param("size") int size,
            @Param("offset") long offset);

    long count(
            @Param("visibility") Visibility visibility,
            @Param("f") ResultSearch.Filter f,
            @Param("evidenceTimeoutCutoff") LocalDateTime evidenceTimeoutCutoff);

    RecognitionResult.Detail detail(
            @Param("visibility") Visibility visibility,
            @Param("id") String id,
            @Param("evidenceTimeoutCutoff") LocalDateTime evidenceTimeoutCutoff);

    ImageRow image(
            @Param("visibility") Visibility visibility,
            @Param("id") String id,
            @Param("evidenceTimeoutCutoff") LocalDateTime evidenceTimeoutCutoff);

    String video(@Param("visibility") Visibility visibility, @Param("id") String id);

    List<Long> groupPlacements(@Param("visibility") Visibility visibility);

    List<Option> options(
            @Param("visibility") Visibility visibility,
            @Param("kind") String kind,
            @Param("window") ResultSearch.Window window,
            @Param("parentId") Long parentId,
            @Param("pattern") String pattern,
            @Param("size") int size,
            @Param("offset") long offset);

    long optionCount(
            @Param("visibility") Visibility visibility,
            @Param("kind") String kind,
            @Param("window") ResultSearch.Window window,
            @Param("parentId") Long parentId,
            @Param("pattern") String pattern);
}
