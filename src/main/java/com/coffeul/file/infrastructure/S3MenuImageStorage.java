package com.coffeul.file.infrastructure;

import com.coffeul.file.application.MenuImageStorage;
import com.coffeul.file.application.MenuImageStorageException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * 비공개 S3 버킷에 올린다. 읽기는 CloudFront(OAC)로만 하므로 객체에 공개 권한(ACL)을 주지 않는다.
 * 키가 매번 새로 생겨 내용이 바뀌지 않으므로 캐시를 1년으로 둔다.
 *
 * <p>{@code FILE_STORAGE=s3}일 때만 만든다 — 조건 없이 두면 로컬 · 테스트에서도 AWS 자격을 찾으려 든다
 * (SesClientConfig와 같은 이유). 자격 증명은 기본 제공자 체인에 맡긴다(EC2는 IAM 역할).
 */
@Component
@ConditionalOnProperty(name = "coffeul.file.storage", havingValue = "s3")
public class S3MenuImageStorage implements MenuImageStorage {

    private static final String CACHE_CONTROL = "public, max-age=31536000, immutable";

    private final S3Client s3Client;
    private final String bucket;

    public S3MenuImageStorage(@Value("${coffeul.aws.region:ap-northeast-2}") String region,
                              @Value("${coffeul.file.bucket:}") String bucket) {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalStateException("coffeul.file.storage=s3 인데 coffeul.file.bucket(FILE_BUCKET)이 비어 있다");
        }
        this.s3Client = S3Client.builder().region(Region.of(region)).build();
        this.bucket = bucket.trim();
    }

    @Override
    public void store(String key, byte[] content, String contentType) {
        try {
            s3Client.putObject(PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .contentType(contentType)
                            .cacheControl(CACHE_CONTROL)
                            .build(),
                    RequestBody.fromBytes(content));
        } catch (SdkException ex) {
            throw new MenuImageStorageException("S3에 올리지 못했다", ex);
        }
    }
}
