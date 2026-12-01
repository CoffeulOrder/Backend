package com.coffeul.member.presentation;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public record MemberRegisterRequest(
        @NotBlank(message = "이메일 인증을 다시 진행해주세요.")
        String verificationToken,

        @JsonAlias("name")
        @NotBlank(message = "닉네임을 입력해주세요.")
        @Size(max = 9, message = "닉네임은 9자 이하로 입력해주세요.")
        String nickname,

        @NotBlank(message = "비밀번호를 입력해주세요.")
        String password,

        @NotEmpty(message = "필수 약관에 동의해주세요.")
        List<@Valid AgreementRequest> agreements
) {

    public record AgreementRequest(
            @NotBlank(message = "약관 종류가 필요해요.")
            String type,

            @NotBlank(message = "약관 버전이 필요해요.")
            @Size(max = 20, message = "약관 버전 형식이 올바르지 않아요.")
            String version,

            boolean agreed
    ) {
    }
}
