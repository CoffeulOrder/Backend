package com.coffeul.file.infrastructure;

import com.coffeul.file.application.MenuImageStorage;
import com.coffeul.file.application.MenuImageStorageException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 로컬 · 테스트용 저장소. AWS 자격 없이 돌도록 디스크에 쓴다 (메일의 log 어댑터와 같은 자리).
 * 올린 파일을 HTTP로 내주지는 않는다 — 응답의 imageUrl은 로컬에서 열리지 않는다.
 */
@Component
@ConditionalOnProperty(name = "coffeul.file.storage", havingValue = "local", matchIfMissing = true)
public class LocalMenuImageStorage implements MenuImageStorage {

    private final Path root;

    public LocalMenuImageStorage(@Value("${coffeul.file.local-dir:${java.io.tmpdir}/coffeul-uploads}") String localDir) {
        this.root = Path.of(localDir).toAbsolutePath().normalize();
    }

    @Override
    public void store(String key, byte[] content, String contentType) {
        Path target = root.resolve(key).normalize();
        if (!target.startsWith(root)) {
            throw new MenuImageStorageException("저장 경로가 저장소 밖을 가리킨다", null);
        }
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content);
        } catch (IOException ex) {
            throw new MenuImageStorageException("디스크에 쓰지 못했다", ex);
        }
    }
}
