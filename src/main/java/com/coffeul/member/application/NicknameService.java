package com.coffeul.member.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.common.response.ApiResponse;
import com.coffeul.member.infrastructure.MemberRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class NicknameService {

    private static final Pattern NICKNAME = Pattern.compile("[가-힣A-Za-z0-9]{1,9}");
    private final MemberRepository members;
    private final List<String> blockedWords;

    public NicknameService(MemberRepository members,
                           @Value("${coffeul.member.nickname-blocked-words:씨발,개새끼,좆,병신,시발,shit,fuck}") String blockedWords) {
        this.members = members;
        this.blockedWords = Arrays.stream(blockedWords.split(",")).map(this::normalize)
                .filter(word -> !word.isBlank()).map(word -> word.toLowerCase(Locale.ROOT)).toList();
    }

    public String validateAvailable(String raw) {
        String nickname = raw == null ? "" : normalize(raw);
        if (!NICKNAME.matcher(nickname).matches()) {
            throw invalid("닉네임은 한글, 영문, 숫자로 1~9자 입력해 주세요.");
        }
        String lowercase = nickname.toLowerCase(Locale.ROOT);
        if (blockedWords.stream().anyMatch(lowercase::contains)) {
            throw invalid("사용할 수 없는 표현이 포함된 닉네임이에요.");
        }
        if (members.existsByNickname(nickname)) {
            throw new BusinessException(MemberErrorCode.NICKNAME_ALREADY_REGISTERED);
        }
        return nickname;
    }

    private String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).strip();
    }

    private BusinessException invalid(String message) {
        return new BusinessException(CommonErrorCode.VALIDATION_FAILED, message,
                List.of(new ApiResponse.FieldError("nickname", message)));
    }
}
