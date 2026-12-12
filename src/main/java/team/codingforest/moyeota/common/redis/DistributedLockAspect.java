package team.codingforest.moyeota.common.redis;

import lombok.RequiredArgsConstructor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;
import team.codingforest.moyeota.common.exception.BusinessException;

import java.util.ArrayList;
import java.util.List;

@Aspect
@Component
@RequiredArgsConstructor
public class DistributedLockAspect {

	private static final String PREFIX = "LOCK:";

	private final RedissonClient redissonClient;
	private final LockKeyResolver keyResolver;
	private final LockTransaction lockTransaction;

	@Around("@annotation(distributedLock)")
	public Object lock(ProceedingJoinPoint joinPoint, DistributedLock distributedLock) throws Throwable {
		List<RLock> acquired = new ArrayList<>();

		try {
			for(String key : keyResolver.resolve(joinPoint, distributedLock.keys())) {
				RLock rlock = redissonClient.getLock(PREFIX + key);

				if(!rlock.tryLock(distributedLock.waitTime(), distributedLock.leaseTime(), distributedLock.timeUnit())) {
					throw new BusinessException(LockErrorCode.LOCK_BUSY);
				}
				acquired.add(rlock);
			}
			return lockTransaction.proceed(joinPoint);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new BusinessException(LockErrorCode.LOCK_BUSY);
		} finally {
			for(int i = acquired.size() - 1; i >= 0; i--) {
				RLock lock = acquired.get(i);

				if(lock.isHeldByCurrentThread()) {
					lock.unlock();
				}
			}
		}
	}
}
