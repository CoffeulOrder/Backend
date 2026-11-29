package com.coffeul.file;

import com.coffeul.file.application.MenuImageStorageException;
import com.coffeul.file.infrastructure.LocalMenuImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalMenuImageStorageTest {

    @TempDir
    Path dir;

    @Test
    void 키_경로대로_디스크에_쓴다() throws Exception {
        new LocalMenuImageStorage(dir.toString()).store("menus/1/a.jpg", new byte[]{1, 2, 3}, "image/jpeg");

        assertThat(Files.readAllBytes(dir.resolve("menus/1/a.jpg"))).containsExactly(1, 2, 3);
    }

    @Test
    void 저장소_밖을_가리키는_키는_쓰지_않는다() {
        assertThatThrownBy(() -> new LocalMenuImageStorage(dir.toString()).store("../outside.jpg", new byte[]{1}, "image/jpeg"))
                .isInstanceOf(MenuImageStorageException.class);
        assertThat(dir.getParent().resolve("outside.jpg")).doesNotExist();
    }
}
