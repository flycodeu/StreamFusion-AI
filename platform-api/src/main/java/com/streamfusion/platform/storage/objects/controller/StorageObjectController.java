package com.streamfusion.platform.storage.objects.controller;

import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.storage.objects.model.StorageObjectCommands;
import com.streamfusion.platform.storage.objects.service.StorageFileService;
import com.streamfusion.platform.storage.objects.service.StorageFolderService;
import com.streamfusion.platform.storage.objects.service.StorageObjectService;
import com.streamfusion.platform.storage.tasks.vo.StorageTaskResponses;
import com.streamfusion.platform.storage.web.StoragePlanExecution;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/storage")
@ModuleAccess("storage")
@RequiredArgsConstructor
public class StorageObjectController {
    private final StorageObjectService objects;
    private final StorageFileService files;
    private final StorageFolderService folders;

    @PostMapping("/scopes/{id}/folder-deletions")
    public ResponseEntity<R<?>> previewFolder(
            @PathVariable long id, @RequestBody StorageObjectCommands.FolderDeletion input) {
        return ResponseEntity.accepted().body(R.success(folders.preview(id, input)));
    }

    @GetMapping("/folder-deletions/{id}")
    public R<?> folderDeletion(@PathVariable long id) {
        return R.success(folders.detail(id));
    }

    @PostMapping("/folder-deletions/{id}/execute")
    public ResponseEntity<R<?>> deleteFolder(
            @PathVariable long id, @RequestBody StoragePlanExecution input) {
        return StorageTaskResponses.accepted(folders.execute(id, input));
    }

    @PostMapping(value = "/scopes/{id}/objects/upload", consumes = "multipart/form-data")
    public ResponseEntity<R<?>> upload(
            @PathVariable long id,
            @RequestParam Long instanceVersion,
            @RequestParam Long scopeVersion,
            @RequestParam(defaultValue = "") String relativePrefix,
            @RequestParam String idempotencyKey,
            @RequestPart("file") org.springframework.web.multipart.MultipartFile file)
            throws java.io.IOException {
        return ResponseEntity.status(201)
                .body(
                        R.success(
                                files.upload(
                                        id,
                                        instanceVersion,
                                        scopeVersion,
                                        relativePrefix,
                                        idempotencyKey,
                                        file)));
    }

    @PostMapping("/scopes/{id}/objects/folder")
    public ResponseEntity<R<?>> folder(
            @PathVariable long id, @RequestBody StorageObjectCommands.Folder input) {
        return ResponseEntity.status(201).body(R.success(files.folder(id, input)));
    }

    @DeleteMapping("/scopes/{id}/object")
    public R<?> deleteObject(
            @PathVariable long id, @RequestBody StorageObjectCommands.DeleteObject input) {
        return R.success(files.delete(id, input));
    }

    @GetMapping("/scopes/{id}/objects")
    public R<?> objects(
            @PathVariable long id,
            @RequestParam(defaultValue = "") String prefix,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit) {
        return R.success(objects.list(id, prefix, cursor, limit));
    }

    @GetMapping("/scopes/{id}/object")
    public R<?> object(@PathVariable long id, @RequestParam String key) {
        return R.success(objects.detail(id, key));
    }

    @GetMapping("/scopes/{id}/object-content")
    public ResponseEntity<
                    org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody>
            content(
                    @PathVariable long id,
                    @RequestParam String key,
                    @RequestParam String objectToken,
                    @RequestParam(defaultValue = "inline") String disposition,
                    @RequestHeader(value = "Range", required = false) String range) {
        return objects.content(id, key, objectToken, disposition, range);
    }
}
