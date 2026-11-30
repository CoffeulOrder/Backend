package com.coffeul.file.application;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class ImageTypeTest {

    @Test
    void 시그니처로_형식을_알아낸다() {
        assertThat(ImageType.detect(TestImages.jpeg())).contains(ImageType.JPEG);
        assertThat(ImageType.detect(TestImages.png())).contains(ImageType.PNG);
        assertThat(ImageType.detect(TestImages.webp())).contains(ImageType.WEBP);
    }

    @Test
    void 받지_않는_형식은_빈_값이다() {
        assertThat(ImageType.detect(TestImages.gif())).isEmpty();
        assertThat(ImageType.detect("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(ImageType.detect("<html><script>alert(1)</script>".getBytes(StandardCharsets.UTF_8))).isEmpty();
        // RIFF 컨테이너지만 WEBP가 아닌 것(WAV).
        assertThat(ImageType.detect(new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E'})).isEmpty();
    }

    @Test
    void 너무_짧거나_없으면_빈_값이다() {
        assertThat(ImageType.detect(null)).isEmpty();
        assertThat(ImageType.detect(new byte[0])).isEmpty();
        assertThat(ImageType.detect(new byte[]{(byte) 0xFF, (byte) 0xD8})).isEmpty();
    }

    @Test
    void 저장할_확장자와_ContentType을_정한다() {
        assertThat(ImageType.JPEG.extension()).isEqualTo("jpg");
        assertThat(ImageType.JPEG.contentType()).isEqualTo("image/jpeg");
        assertThat(ImageType.WEBP.contentType()).isEqualTo("image/webp");
    }
}
