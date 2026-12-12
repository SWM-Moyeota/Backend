package team.codingforest.moyeota.common.redis;

import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import team.codingforest.moyeota.common.exception.BusinessException;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class DistributedLockAspectUnitTest {
    private static final String MEMBER_KEY = "party-member:7";
    private static final String PARTY_KEY = "party:123";
    private static final long WAIT_MILLIS = 1500;
    private static final long LEASE_MILLIS = 5000;

    @Mock
    private RedissonClient redissonClient;
    @Mock
    private LockKeyResolver keyResolver;
    @Mock
    private LockTransaction lockTransaction;
    @Mock
    private ProceedingJoinPoint joinPoint;
    @Mock
    private RLock memberLock;
    @Mock
    private RLock partyLock;

    @InjectMocks
    private DistributedLockAspect aspect;

    @AfterEach
    void clearInterruptFlag() {
        Thread.interrupted();
    }

    @DisplayName("lock - 적힌 순서로 락을 잡고 본문을 실행한 뒤 거꾸로 푼다")
    @Test
    void lock() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("twoKeys");
        doReturn(List.of(MEMBER_KEY, PARTY_KEY)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));
        doReturn(memberLock).when(redissonClient).getLock(eq("LOCK:" + MEMBER_KEY));
        doReturn(partyLock).when(redissonClient).getLock(eq("LOCK:" + PARTY_KEY));
        doReturn(true).when(memberLock).tryLock(eq(WAIT_MILLIS), eq(LEASE_MILLIS), eq(TimeUnit.MILLISECONDS));
        doReturn(true).when(partyLock).tryLock(eq(WAIT_MILLIS), eq(LEASE_MILLIS), eq(TimeUnit.MILLISECONDS));
        doReturn(true).when(memberLock).isHeldByCurrentThread();
        doReturn(true).when(partyLock).isHeldByCurrentThread();
        doReturn("result").when(lockTransaction).proceed(eq(joinPoint));

        /*
         * test
         */
        Object result = aspect.lock(joinPoint, annotation);

        /*
         * verify
         */
        assertThat(result).isEqualTo("result");

        InOrder order = inOrder(memberLock, partyLock, lockTransaction);
        order.verify(memberLock).tryLock(eq(WAIT_MILLIS), eq(LEASE_MILLIS), eq(TimeUnit.MILLISECONDS));
        order.verify(partyLock).tryLock(eq(WAIT_MILLIS), eq(LEASE_MILLIS), eq(TimeUnit.MILLISECONDS));
        order.verify(lockTransaction).proceed(eq(joinPoint));
        order.verify(partyLock).unlock();
        order.verify(memberLock).unlock();
    }

    @DisplayName("lock - 어노테이션에 적은 대기·임대 시간으로 락을 잡는다")
    @Test
    void lock_usesAnnotationTimes() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("customTimes");
        doReturn(List.of(PARTY_KEY)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));
        doReturn(partyLock).when(redissonClient).getLock(eq("LOCK:" + PARTY_KEY));
        doReturn(true).when(partyLock).tryLock(eq(3L), eq(10L), eq(TimeUnit.SECONDS));
        doReturn(true).when(partyLock).isHeldByCurrentThread();

        /*
         * test
         */
        aspect.lock(joinPoint, annotation);

        /*
         * verify
         */
        verify(partyLock).tryLock(eq(3L), eq(10L), eq(TimeUnit.SECONDS));
        verify(partyLock).unlock();
    }

    @DisplayName("lock - 락을 못 잡으면 LOCK_BUSY 이고 본문을 실행하지 않는다")
    @Test
    void lock_busy() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("oneKey");
        doReturn(List.of(PARTY_KEY)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));
        doReturn(partyLock).when(redissonClient).getLock(eq("LOCK:" + PARTY_KEY));
        doReturn(false).when(partyLock).tryLock(anyLong(), anyLong(), any());

        /*
         * test
         */
        Throwable thrown = catchThrowable(() -> aspect.lock(joinPoint, annotation));

        /*
         * verify
         */
        assertBusinessException(thrown, LockErrorCode.LOCK_BUSY);
        verifyNoInteractions(lockTransaction);
        verify(partyLock, never()).unlock();
    }

    @DisplayName("lock - 두 번째 락을 못 잡으면 먼저 잡은 락만 풀고 본문을 실행하지 않는다")
    @Test
    void lock_secondBusy() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("twoKeys");
        doReturn(List.of(MEMBER_KEY, PARTY_KEY)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));
        doReturn(memberLock).when(redissonClient).getLock(eq("LOCK:" + MEMBER_KEY));
        doReturn(partyLock).when(redissonClient).getLock(eq("LOCK:" + PARTY_KEY));
        doReturn(true).when(memberLock).tryLock(anyLong(), anyLong(), any());
        doReturn(false).when(partyLock).tryLock(anyLong(), anyLong(), any());
        doReturn(true).when(memberLock).isHeldByCurrentThread();

        /*
         * test
         */
        Throwable thrown = catchThrowable(() -> aspect.lock(joinPoint, annotation));

        /*
         * verify
         */
        assertBusinessException(thrown, LockErrorCode.LOCK_BUSY);
        verifyNoInteractions(lockTransaction);
        verify(memberLock).unlock();
        verify(partyLock, never()).unlock();
    }

    @DisplayName("lock - 본문이 예외를 던져도 락을 풀고 그 예외를 그대로 전한다")
    @Test
    void lock_bodyThrows() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("oneKey");
        IllegalStateException failure = new IllegalStateException("본문 실패");
        doReturn(List.of(PARTY_KEY)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));
        doReturn(partyLock).when(redissonClient).getLock(eq("LOCK:" + PARTY_KEY));
        doReturn(true).when(partyLock).tryLock(anyLong(), anyLong(), any());
        doReturn(true).when(partyLock).isHeldByCurrentThread();
        doThrow(failure).when(lockTransaction).proceed(eq(joinPoint));

        /*
         * test
         */
        Throwable thrown = catchThrowable(() -> aspect.lock(joinPoint, annotation));

        /*
         * verify
         */
        assertThat(thrown).isSameAs(failure);
        verify(partyLock).unlock();
    }

    @DisplayName("lock - 임대 시간이 지나 이미 풀린 락은 다시 풀지 않는다")
    @Test
    void lock_leaseExpired() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("oneKey");
        doReturn(List.of(PARTY_KEY)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));
        doReturn(partyLock).when(redissonClient).getLock(eq("LOCK:" + PARTY_KEY));
        doReturn(true).when(partyLock).tryLock(anyLong(), anyLong(), any());
        doReturn(false).when(partyLock).isHeldByCurrentThread();
        doReturn("result").when(lockTransaction).proceed(eq(joinPoint));

        /*
         * test
         */
        Object result = aspect.lock(joinPoint, annotation);

        /*
         * verify
         */
        assertThat(result).isEqualTo("result");
        verify(partyLock, never()).unlock();
    }

    @DisplayName("lock - 락을 기다리다 인터럽트되면 LOCK_BUSY 이고 인터럽트 표시를 되살린다")
    @Test
    void lock_interrupted() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("oneKey");
        doReturn(List.of(PARTY_KEY)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));
        doReturn(partyLock).when(redissonClient).getLock(eq("LOCK:" + PARTY_KEY));
        doThrow(new InterruptedException()).when(partyLock).tryLock(anyLong(), anyLong(), any());

        /*
         * test
         */
        Throwable thrown = catchThrowable(() -> aspect.lock(joinPoint, annotation));

        /*
         * verify
         */
        assertBusinessException(thrown, LockErrorCode.LOCK_BUSY);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        verifyNoInteractions(lockTransaction);
    }

    @DisplayName("lock - 키를 만들지 못하면 락을 잡지 않는다")
    @Test
    void lock_keyInvalid() throws Throwable {

        /*
         * settings
         */
        DistributedLock annotation = annotation("oneKey");
        doThrow(new BusinessException(LockErrorCode.LOCK_KEY_INVALID)).when(keyResolver).resolve(eq(joinPoint), eq(annotation.keys()));

        /*
         * test
         */
        Throwable thrown = catchThrowable(() -> aspect.lock(joinPoint, annotation));

        /*
         * verify
         */
        assertBusinessException(thrown, LockErrorCode.LOCK_KEY_INVALID);
        verifyNoInteractions(redissonClient, lockTransaction);
    }

    private static DistributedLock annotation(String methodName) throws NoSuchMethodException {
        return Annotated.class.getDeclaredMethod(methodName).getAnnotation(DistributedLock.class);
    }

    private static void assertBusinessException(Throwable thrown, LockErrorCode expected) {
        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getErrorCode()).isEqualTo(expected);
    }

    static class Annotated {
        @DistributedLock(keys = "'party:' + #partyId")
        void oneKey() {
        }

        @DistributedLock(keys = {"'party-member:' + #memberId", "'party:' + #partyId"})
        void twoKeys() {
        }

        @DistributedLock(keys = "'party:' + #partyId", waitTime = 3, leaseTime = 10, timeUnit = TimeUnit.SECONDS)
        void customTimes() {
        }
    }
}
