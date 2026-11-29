package com.coffeul.file;

import com.coffeul.file.api.MenuImageKeys;
import com.coffeul.file.application.TestImages;
import com.coffeul.file.infrastructure.S3MenuImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 S3 버킷에 올리고 CDN 주소로 읽히는지 확인한다. CI에서는 돌지 않는다 — AWS 자격이 있는 자리에서만 직접 돌린다.
 * <pre>FILE_LIVE_BUCKET=버킷 FILE_LIVE_CDN=https://xxxx.cloudfront.net ./mvnw -Dtest=S3MenuImageStorageLiveTest test</pre>
 * 매장 ID 0 아래에 파일이 하나 남는다(menus/0/...). 버킷에 삭제 권한을 주지 않으려고 지우지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "FILE_LIVE_BUCKET", matches = ".+")
class S3MenuImageStorageLiveTest {

    @Test
    void 올린_사진이_CDN_주소로_읽힌다() throws Exception {
        String key = MenuImageKeys.of(0, UUID.randomUUID().toString(), "png");
        byte[] image = TestImages.png();

        new S3MenuImageStorage("ap-northeast-2", System.getenv("FILE_LIVE_BUCKET")).store(key, image, "image/png");

        HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(System.getenv("FILE_LIVE_CDN") + "/" + key)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(image);
        assertThat(response.headers().firstValue("content-type")).contains("image/png");
        assertThat(response.headers().firstValue("cache-control")).contains("public, max-age=31536000, immutable");
    }
}
