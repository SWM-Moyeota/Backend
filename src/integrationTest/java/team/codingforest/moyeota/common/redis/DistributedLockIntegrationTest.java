package team.codingforest.moyeota.common.redis;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import team.codingforest.moyeota.common.exception.BusinessException;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 *  실제 Redis 로 @DistributedLock 이 동작하는지 본다. 단위 테스트는 프록시가 없어 어노테이션을 타지 않으므로,
 *  락이 실제로 걸리는지·트랜잭션이 락 안쪽에서 열리는지·커밋 뒤에 풀리는지는 여기서만 확인된다
 */
@SpringBootTest
@Import(DistributedLockIntegrationTest.TestBeans.class)
class DistributedLockIntegrationTest {

    @Autowired LockedJob job;
    @Autowired RedissonClient redissonClient;
    @Autowired TransactionTemplate tx;

    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final String id = UUID.randomUUID().toString();

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    @Test
    void 어노테이션이_붙은_빈은_프록시로_감싸진다() {
        assertThat(AopUtils.isAopProxy(job)).isTrue();
    }

    @Test
    void 본문은_락을_쥔_채_트랜잭션_안에서_돌고_끝나면_락이_풀린다() {
        boolean[] seen = job.run(id, () -> new boolean[]{
                TransactionSynchronizationManager.isActualTransactionActive(),
                lock(id).isHeldByCurrentThread()});

        assertThat(seen[0]).as("본문은 트랜잭션 안이다").isTrue();
        assertThat(seen[1]).as("본문은 락을 쥐고 있다").isTrue();
        assertThat(lock(id).isLocked()).as("끝나면 락이 풀린다").isFalse();
    }

    @Test
    void 커밋이_끝난_뒤에_락이_풀린다() {
        AtomicBoolean lockedAtCommit = new AtomicBoolean();

        job.run(id, () -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    lockedAtCommit.set(lock(id).isLocked());
                }
            });
            return null;
        });

        assertThat(lockedAtCommit).as("커밋되는 순간에는 아직 락을 쥐고 있다").isTrue();
        assertThat(lock(id).isLocked()).isFalse();
    }

    @Test
    void 본문이_예외를_던지면_롤백하고_락을_푼_뒤_그_예외를_전한다() {
        IllegalStateException failure = new IllegalStateException("본문 실패");
        AtomicInteger completion = new AtomicInteger(-1);

        Throwable thrown = catchThrowable(() -> job.run(id, () -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    completion.set(status);
                }
            });
            throw failure;
        }));

        assertThat(thrown).isSameAs(failure);
        assertThat(completion).hasValue(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(lock(id).isLocked()).isFalse();
    }

    @Test
    void 같은_키를_쥔_호출이_있으면_대기_시간이_지나_LOCK_BUSY_이고_본문을_실행하지_않는다() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean secondBodyRan = new AtomicBoolean();

        Future<?> holder = pool.submit(() -> job.run(id, () -> {
            entered.countDown();
            awaitQuietly(release);
            return null;
        }));
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        Throwable thrown = catchThrowable(() -> job.run(id, () -> {
            secondBodyRan.set(true);
            return null;
        }));

        release.countDown();
        holder.get(5, TimeUnit.SECONDS);

        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getErrorCode()).isEqualTo(LockErrorCode.LOCK_BUSY);
        assertThat(secondBodyRan).isFalse();
        assertThat(job.run(id, () -> "다음 호출")).as("앞선 호출이 끝나면 다시 잡힌다").isEqualTo("다음 호출");
    }

    @Test
    void 같은_키를_기다리던_호출은_앞선_호출이_끝나야_본문에_들어간다() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean firstFinished = new AtomicBoolean();
        AtomicBoolean secondSawFirstFinished = new AtomicBoolean();

        Future<?> first = pool.submit(() -> job.runPatiently(id, () -> {
            entered.countDown();
            awaitQuietly(release);
            firstFinished.set(true);
            return null;
        }));
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        Future<?> second = pool.submit(() -> job.runPatiently(id, () -> {
            secondSawFirstFinished.set(firstFinished.get());
            return null;
        }));
        Thread.sleep(300);
        assertThat(second.isDone()).as("앞선 호출이 락을 쥔 동안에는 들어가지 못한다").isFalse();

        release.countDown();
        first.get(5, TimeUnit.SECONDS);
        second.get(5, TimeUnit.SECONDS);

        assertThat(secondSawFirstFinished).isTrue();
    }

    @Test
    void 키가_다르면_서로_기다리지_않는다() throws Exception {
        String other = UUID.randomUUID().toString();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Future<?> holder = pool.submit(() -> job.run(id, () -> {
            entered.countDown();
            awaitQuietly(release);
            return null;
        }));
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        String result = job.run(other, () -> "다른 키");

        release.countDown();
        holder.get(5, TimeUnit.SECONDS);

        assertThat(result).isEqualTo("다른 키");
    }

    @Test
    void 바깥_트랜잭션_안에서_불러도_새_트랜잭션으로_커밋한_뒤_락을_푼다() {
        AtomicBoolean lockedAtCommit = new AtomicBoolean();
        AtomicBoolean lockedAfterReturn = new AtomicBoolean(true);

        tx.executeWithoutResult(status -> {
            job.run(id, () -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        lockedAtCommit.set(lock(id).isLocked());
                    }
                });
                return null;
            });
            lockedAfterReturn.set(lock(id).isLocked());
        });

        assertThat(lockedAtCommit).as("바깥 트랜잭션이 끝나기 전에 안쪽이 먼저 커밋된다").isTrue();
        assertThat(lockedAfterReturn).as("바깥 트랜잭션이 아직 열려 있어도 락은 풀려 있다").isFalse();
    }

    private RLock lock(String id) {
        return redissonClient.getLock("LOCK:it-lock:" + id);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        LockedJob lockedJob() {
            return new LockedJob();
        }
    }

    public static class LockedJob {

        @DistributedLock(keys = "'it-lock:' + #id", waitTime = 300)
        public <T> T run(String id, Supplier<T> body) {
            return body.get();
        }

        @DistributedLock(keys = "'it-lock:' + #id", waitTime = 4000)
        public <T> T runPatiently(String id, Supplier<T> body) {
            return body.get();
        }
    }
}
