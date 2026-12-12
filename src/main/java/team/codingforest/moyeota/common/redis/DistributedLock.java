package team.codingforest.moyeota.common.redis;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.TimeUnit;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface DistributedLock {
	String[] keys();
	long waitTime() default 1500;
	long leaseTime() default 5000;
	TimeUnit timeUnit() default TimeUnit.MILLISECONDS;
}
