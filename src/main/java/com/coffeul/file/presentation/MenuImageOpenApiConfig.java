package com.coffeul.file.presentation;

import io.swagger.v3.oas.models.media.Content;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;

/** 요청 매핑·오류 응답을 바꾸지 않고 사진 업로드의 생성 문서만 보정한다. */
@Configuration
public class MenuImageOpenApiConfig {

    @Bean
    public OpenApiCustomizer menuImageUploadContent() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            var path = openApi.getPaths().get("/api/v1/staff/stores/{storeId}/menu-images");
            if (path == null || path.getPost() == null) {
                return;
            }
            var body = path.getPost().getRequestBody();
            if (body == null || body.getContent() == null) {
                return;
            }
            // springdoc 2.8.6은 consumes 미지정 RequestPart를 JSON으로 추론한다.
            // 추론된 바이너리 file 스키마를 유지하고 요청 매체만 실제 계약으로 고친다.
            var mediaType = body.getContent().get(MediaType.APPLICATION_JSON_VALUE);
            if (mediaType != null) {
                body.setContent(new Content().addMediaType(MediaType.MULTIPART_FORM_DATA_VALUE, mediaType));
            }
        };
    }
}
