package com.streamfusion.platform.algorithm.result;

import com.streamfusion.platform.algorithm.result.mapper.RecognitionResultMapper.Option;
import com.streamfusion.platform.algorithm.result.mapper.RecognitionResultMapper.OptionKind;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/algorithm/events")
@ModuleAccess("algorithm_result")
@RequiredArgsConstructor
public class RecognitionResultController {
    private final RecognitionResultService results;
    private final RecognitionImageService images;
    private final RecognitionVideoService videos;

    @PostMapping("/search")
    public R<PageResultVo<RecognitionResult>> search(@Valid @RequestBody ResultSearch request) {
        return R.success(results.search(request));
    }

    @GetMapping("/filter-options")
    public R<PageResultVo<Option>> options(
            @RequestParam OptionKind kind,
            @RequestParam(required = false) String parentId,
            @RequestParam(required = false) @Size(max = 128) String keyword,
            @RequestParam(required = false) LocalDate dateFrom,
            @RequestParam(required = false) LocalDate dateTo,
            @ModelAttribute PageQueryDto page) {
        return R.success(results.options(kind, parentId, keyword, dateFrom, dateTo, page));
    }

    @GetMapping("/{eventId}")
    public R<RecognitionResult.Detail> detail(@PathVariable UUID eventId) {
        return R.success(results.detail(eventId));
    }

    @GetMapping("/{eventId}/video")
    public ResponseEntity<StreamingResponseBody> video(
            @PathVariable UUID eventId,
            @RequestHeader(value = "Range", required = false) String range) {
        return videos.open(eventId, range);
    }

    @GetMapping("/{eventId}/images/annotated")
    public ResponseEntity<byte[]> image(@PathVariable UUID eventId) {
        return images.image(eventId);
    }
}
