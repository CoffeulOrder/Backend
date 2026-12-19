package com.coffeul.order.presentation;

import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;

/** 영수증 응답의 생성 문서를 실제 JSON 응답에 맞춘다. */
@Configuration
public class OrderReceiptOpenApiConfig {

    @Bean
    public OpenApiCustomizer receiptResponseContract() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            var path = openApi.getPaths().get("/api/v1/orders/{orderId}/receipt");
            if (path == null || path.getGet() == null) {
                return;
            }

            var success = path.getGet().getResponses().get("200");
            // 매체를 애너테이션에 지정하면 springdoc이 제네릭 응답 스키마를 생성하지 않는다.
            var inferredContent = success.getContent().get(MediaType.ALL_VALUE);
            if (inferredContent != null) {
                success.setContent(new Content().addMediaType(MediaType.APPLICATION_JSON_VALUE, inferredContent));
            }

            Schema<?> receipt = openApi.getComponents().getSchemas().get("OrderReceiptResponse");
            var seller = receipt.getProperties().get("seller");
            // OpenAPI 3.1에서 기존 $ref와 anyOf를 같은 위치에 두면 null을 허용하지 않는다.
            var missingSeller = new Schema<>();
            missingSeller.addType("null");
            receipt.addProperty("seller", new ComposedSchema().addAnyOfItem(seller).addAnyOfItem(missingSeller));
        };
    }
}
