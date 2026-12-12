package team.codingforest.moyeota.common.redis;

import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.stereotype.Component;
import team.codingforest.moyeota.common.exception.BusinessException;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

@Slf4j
@Component
public class LockKeyResolver {

	private final ExpressionParser parser = new SpelExpressionParser();
	private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();

	public List<String> resolve(ProceedingJoinPoint joinPoint, String[] expressions) {
		Method method = ((MethodSignature) joinPoint.getSignature()).getMethod();
		EvaluationContext context = new MethodBasedEvaluationContext(joinPoint.getTarget(), method, joinPoint.getArgs(), parameterNames);

		return Arrays.stream(expressions).map(expression -> evaluate(expression, context)).toList();
	}

	private String evaluate(String expression, EvaluationContext context) {
		String key = parser.parseExpression(expression).getValue(context, String.class);

		if(key == null || key.isBlank() || key.contains("null")) {
			log.error("락 키를 만들 수 없습니다 expression={}", expression);
			throw new BusinessException(LockErrorCode.LOCK_KEY_INVALID);
		}
		return key;
	}
}
