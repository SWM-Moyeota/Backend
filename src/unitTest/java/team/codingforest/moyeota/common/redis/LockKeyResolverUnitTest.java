package team.codingforest.moyeota.common.redis;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import team.codingforest.moyeota.common.exception.BusinessException;

import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class LockKeyResolverUnitTest {
    private static final Long PARTY_ID = 123L;
    private static final Long MEMBER_ID = 7L;

    private final LockKeyResolver resolver = new LockKeyResolver();

    @DisplayName("resolve - 식의 #이름 자리에 같은 이름의 파라미터 값이 들어간다")
    @Test
    void resolve() throws Exception {

        /*
         * settings
         */
        ProceedingJoinPoint joinPoint = joinPoint("join", new Class<?>[]{Long.class, Long.class}, PARTY_ID, MEMBER_ID);

        /*
         * test
         */
        List<String> keys = resolver.resolve(joinPoint, new String[]{"'party:' + #partyId"});

        /*
         * verify
         */
        assertThat(keys).containsExactly("party:123");
    }

    @DisplayName("resolve - 식이 여러 개면 적힌 순서대로 키를 돌려준다")
    @Test
    void resolve_keepsOrder() throws Exception {

        /*
         * settings
         */
        ProceedingJoinPoint joinPoint = joinPoint("join", new Class<?>[]{Long.class, Long.class}, PARTY_ID, MEMBER_ID);

        /*
         * test
         */
        List<String> keys = resolver.resolve(joinPoint, new String[]{"'party-member:' + #memberId", "'party:' + #partyId"});

        /*
         * verify
         */
        assertThat(keys).containsExactly("party-member:7", "party:123");
    }

    @DisplayName("resolve - 값이 달라지면 키도 달라진다")
    @Test
    void resolve_differentValues() throws Exception {

        /*
         * settings
         */
        ProceedingJoinPoint first = joinPoint("join", new Class<?>[]{Long.class, Long.class}, 123L, MEMBER_ID);
        ProceedingJoinPoint second = joinPoint("join", new Class<?>[]{Long.class, Long.class}, 456L, MEMBER_ID);
        String[] expressions = {"'party:' + #partyId"};

        /*
         * test
         */
        List<String> firstKeys = resolver.resolve(first, expressions);
        List<String> secondKeys = resolver.resolve(second, expressions);

        /*
         * verify
         */
        assertThat(firstKeys).containsExactly("party:123");
        assertThat(secondKeys).containsExactly("party:456");
    }

    @DisplayName("resolve - 파라미터가 record 면 접근자 호출로 값을 꺼낸다")
    @Test
    void resolve_recordAccessor() throws Exception {

        /*
         * settings
         */
        ProceedingJoinPoint joinPoint = joinPoint("open", new Class<?>[]{Command.class}, new Command(MEMBER_ID));

        /*
         * test
         */
        List<String> keys = resolver.resolve(joinPoint, new String[]{"'party-member:' + #command.creatorId()"});

        /*
         * verify
         */
        assertThat(keys).containsExactly("party-member:7");
    }

    @DisplayName("resolve - 키에 값이 채워지지 않으면 LOCK_KEY_INVALID")
    @ParameterizedTest(name = "expression={0}")
    @ValueSource(strings = {
            "'party:' + #partyID",
            "'party:' + #unknown",
            "#unknown",
            "''",
            "'   '"})
    void resolve_invalidKey(String expression) throws Exception {

        /*
         * settings
         */
        ProceedingJoinPoint joinPoint = joinPoint("join", new Class<?>[]{Long.class, Long.class}, PARTY_ID, MEMBER_ID);

        /*
         * test
         */
        Throwable thrown = catchThrowable(() -> resolver.resolve(joinPoint, new String[]{expression}));

        /*
         * verify
         */
        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getErrorCode()).isEqualTo(LockErrorCode.LOCK_KEY_INVALID);
    }

    @DisplayName("resolve - 파라미터 값이 null 이면 LOCK_KEY_INVALID")
    @Test
    void resolve_nullArgument() throws Exception {

        /*
         * settings
         */
        ProceedingJoinPoint joinPoint = joinPoint("join", new Class<?>[]{Long.class, Long.class}, null, MEMBER_ID);

        /*
         * test
         */
        Throwable thrown = catchThrowable(() -> resolver.resolve(joinPoint, new String[]{"'party:' + #partyId"}));

        /*
         * verify
         */
        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getErrorCode()).isEqualTo(LockErrorCode.LOCK_KEY_INVALID);
    }

    private static ProceedingJoinPoint joinPoint(String methodName, Class<?>[] parameterTypes, Object... args) throws Exception {
        Method method = Target.class.getDeclaredMethod(methodName, parameterTypes);
        MethodSignature signature = mock(MethodSignature.class);
        doReturn(method).when(signature).getMethod();

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        doReturn(signature).when(joinPoint).getSignature();
        doReturn(new Target()).when(joinPoint).getTarget();
        doReturn(args).when(joinPoint).getArgs();

        return joinPoint;
    }

    record Command(long creatorId) {
    }

    static class Target {
        void join(Long partyId, Long memberId) {
        }

        void open(Command command) {
        }
    }
}
