package com.coffeul.member;

import com.coffeul.member.application.StudentReverifyFlagJob;
import com.coffeul.member.infrastructure.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 기동 보정이 실패해도 서버 기동을 막지 않는지 본다. 실패를 만들려면 저장소·트랜잭션 매니저가 던져야 해서 둘만 대체한다.
 */
class StudentReverifyStartupFailureTest {

    private MemberRepository members;
    private PlatformTransactionManager transactionManager;
    private StudentReverifyFlagJob job;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        members = mock(MemberRepository.class);
        transactionManager = mock(PlatformTransactionManager.class);
        ObjectProvider<Clock> clocks = mock(ObjectProvider.class);
        when(clocks.getIfAvailable(any())).thenReturn(Clock.fixed(Instant.parse("2027-03-01T00:00:00Z"), ZoneOffset.UTC));
        job = new StudentReverifyFlagJob(members, clocks, new TransactionTemplate(transactionManager));
    }

    @Test
    void 기동_보정이_DB_오류로_실패하면_롤백하고_예외를_밖으로_던지지_않는다() {
        when(members.markStudentReverifyRequired(any())).thenThrow(new IllegalStateException("DB 연결 끊김"));

        assertThatCode(job::reconcileOnStartup).doesNotThrowAnyException();

        verify(members).markStudentReverifyRequired(any());
        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void 커밋_단계에서_롤백_전용_예외가_나도_서버_기동을_막지_않는다() {
        doThrow(new UnexpectedRollbackException("롤백 전용으로 표시됨")).when(transactionManager).commit(any());

        assertThatCode(job::reconcileOnStartup).doesNotThrowAnyException();

        verify(transactionManager).commit(any());
    }
}
