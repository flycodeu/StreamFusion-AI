package com.streamfusion.platform.algorithm.result;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.algorithm.result.mapper.RecognitionResultMapper;
import com.streamfusion.platform.algorithm.result.mapper.RecognitionResultMapper.Option;
import com.streamfusion.platform.algorithm.result.mapper.RecognitionResultMapper.OptionKind;
import com.streamfusion.platform.camera.group.CameraGroupTree;
import com.streamfusion.platform.camera.group.mapper.CameraGroupMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class RecognitionResultService {
    private final RecognitionResultMapper mapper;
    private final CameraAccessService access;
    private final CameraGroupMapper groupMapper;
    private final ObjectMapper json;
    private final Clock clock;

    public PageResultVo<RecognitionResult> search(ResultSearch request) {
        var page = request.toPage();
        var tree = new CameraGroupTree(groupMapper.allBounded());
        var scope = access.visibility(access.readActor(), tree);
        var filter = request.filter(tree, clock);
        var cutoff = ResultSearch.evidenceTimeoutCutoff(clock);
        return new PageResultVo<>(
                mapper.list(scope, filter, cutoff, request.getSize(), page.offset()),
                request.getPage(),
                request.getSize(),
                mapper.count(scope, filter, cutoff));
    }

    public RecognitionResult.Detail detail(UUID id) {
        var row =
                mapper.detail(
                        access.visibility(access.readActor()),
                        id.toString(),
                        ResultSearch.evidenceTimeoutCutoff(clock));
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        row.setBoxes(array(row.getBoxesJson()));
        row.setOutput(array(row.getOutputJson()));
        row.setGroupPath(array(row.getGroupPathJson()));
        if (row.getVideoJson() != null && "ALARM".equals(row.getResultKind()))
            row.setVideo(VideoEvidence.read(json, row.getVideoJson(), id).view());
        return row;
    }

    private JsonNode array(String value) {
        try {
            return value == null ? null : json.readTree(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid stored result JSON", ex);
        }
    }

    public PageResultVo<Option> options(
            OptionKind kind,
            String parentId,
            String keyword,
            LocalDate from,
            LocalDate to,
            PageQueryDto request) {
        var page = request.toPage();
        var range = ResultSearch.window(from, to, clock);
        var tree = new CameraGroupTree(groupMapper.allBounded());
        var scope = access.visibility(access.readActor(), tree);
        var parent =
                parentId == null
                        ? null
                        : parentId.equals("0")
                                ? Long.valueOf(0)
                                : DecimalInput.id(parentId, "parentId");
        var search = keyword == null ? "" : keyword.strip().toLowerCase(Locale.ROOT);
        if (kind == OptionKind.GROUP) {
            var ancestors = new HashSet<Long>();
            for (var group : mapper.groupPlacements(scope)) ancestors.addAll(tree.ancestors(group));
            var candidates =
                    tree.all().stream()
                            .filter(g -> ancestors.contains(g.getId()))
                            .filter(
                                    g ->
                                            parent == null
                                                    || (parent == 0
                                                            ? g.getParentId() == null
                                                            : parent.equals(g.getParentId())))
                            .filter(g -> g.getName().toLowerCase(Locale.ROOT).contains(search))
                            .map(
                                    g ->
                                            new Option(
                                                    g.getId().toString(),
                                                    g.getName(),
                                                    g.getParentId() == null
                                                            ? null
                                                            : g.getParentId().toString()))
                            .toList();
            return new PageResultVo<>(
                    candidates.stream().skip(page.offset()).limit(request.getSize()).toList(),
                    request.getPage(),
                    request.getSize(),
                    candidates.size());
        }
        var pattern = search.isEmpty() ? null : SqlPatterns.containsPattern(search);
        return new PageResultVo<>(
                mapper.options(
                        scope,
                        kind.name(),
                        range,
                        parent,
                        pattern,
                        request.getSize(),
                        page.offset()),
                request.getPage(),
                request.getSize(),
                mapper.optionCount(scope, kind.name(), range, parent, pattern));
    }
}
