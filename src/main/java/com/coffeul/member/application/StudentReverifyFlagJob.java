package com.coffeul.member.application;

import com.coffeul.auth.api.StudentTerm;
import com.coffeul.member.infrastructure.MemberRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;

/**
 * 학기 경계(3/1·9/1)의 재학생 재인증 필요 표시를 맞춘다.
 * 매일 00:05 KST와 서버 기동 직후에 돌며, 학기 경계가 아닌 날은 바꿀 행이 없다. 같은 작업을 여러 번 돌려도 결과가 같고,
 * 서버가 경계 시각에 내려가 있었어도 다음 실행이 이어서 맞춘다.
 * 로그인·갱신을 막는 판정은 이 표시가 아니라 student_verified_at과 학기 비교가 그대로 맡는다.
 */
@Component
public class StudentReverifyFlagJob {

    private static final Logger log = LoggerFactory.getLogger(StudentReverifyFlagJob.class);

    private final MemberRepository members;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public StudentReverifyFlagJob(MemberRepository members, ObjectProvider<Clock> clocks,
                                  TransactionTemplate transactions) {
        this.members = members;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.transactions = transactions;
    }

    /**
     * 서버가 뜨면 한 번 맞춘다. 표시 컬럼을 처음 배포한 직후나 경계 시각에 서버가 내려가 있던 뒤에는 다음 00:05까지
     * 모든 계정이 "인증 완료"로 보이기 때문이다. 실패해도 서버 기동은 막지 않는다 — 다음 00:05 실행이 같은 일을 한다.
     * 예외를 이 메서드 안에서 잡으려고 트랜잭션은 템플릿으로 열고 닫는다. @Transactional 안에서 잡으면
     * 롤백 표시가 남아 커밋 때 UnexpectedRollbackException이 다시 나온다.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reconcileOnStartup() {
        try {
            transactions.executeWithoutResult(status -> reconcile(clock.instant()));
        } catch (RuntimeException ex) {
            log.error("재학생 재인증 표시 기동 보정에 실패했다 — 서버는 계속 뜨고 다음 정기 실행이 다시 맞춘다", ex);
        }
    }

    // 자기 호출은 프록시를 타지 않으므로 스케줄 진입점에도 @Transactional을 단다 (VerificationCleanupJob과 같은 이유).
    @Transactional
    @Scheduled(cron = "${coffeul.student-reverify.reconcile-cron:0 5 0 * * *}", zone = "${coffeul.business-zone:Asia/Seoul}")
    public void scheduledRun() {
        reconcile(clock.instant());
    }

    @Transactional
    public void reconcile(Instant now) {
        Instant termStart = StudentTerm.at(now).startsAt();
        int marked = members.markStudentReverifyRequired(termStart);
        int cleared = members.clearStudentReverifyRequired(termStart);
        log.info("재학생 재인증 표시 맞춤 — 표시 {}건, 해제 {}건", marked, cleared);
    }
}
