package team.codingforest.moyeota.matching.party;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Transactional;
import team.codingforest.moyeota.common.redis.DistributedLock;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PartyLockUnitTest {

    @DisplayName("방을 바꾸는 메서드는 방 락을 잡는다")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"leave", "confirm", "arrive", "depart", "autoClose"})
    void partyLock(String methodName) {

        /*
         * test
         */
        DistributedLock lock = method(PartyService.class, methodName).getAnnotation(DistributedLock.class);

        /*
         * verify
         */
        assertThat(lock).isNotNull();
        assertThat(lock.keys()).containsExactly("'party:' + #partyId");
    }

    @DisplayName("join 은 사용자 락을 먼저 잡고 방 락을 잡는다")
    @Test
    void join_locksMemberBeforeParty() {

        /*
         * test
         */
        DistributedLock lock = method(PartyService.class, "join").getAnnotation(DistributedLock.class);

        /*
         * verify
         */
        assertThat(lock).isNotNull();
        assertThat(lock.keys()).containsExactly("'party-member:' + #memberId", "'party:' + #partyId");
    }

    @DisplayName("방을 만드는 메서드는 join 과 같은 사용자 락을 잡는다")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"open", "reserve"})
    void memberLock(String methodName) {

        /*
         * test
         */
        DistributedLock lock = method(PartyOpener.class, methodName).getAnnotation(DistributedLock.class);

        /*
         * verify
         */
        assertThat(lock).isNotNull();
        assertThat(lock.keys()).containsExactly("'party-member:' + #command.creatorId()");
    }

    @DisplayName("락을 잡는 메서드에는 @Transactional 을 붙이지 않는다 - 트랜잭션은 락 안쪽에서 따로 연다")
    @Test
    void lockedMethodsAreNotTransactional() {

        /*
         * test
         */
        List<String> both = List.of(PartyService.class, PartyOpener.class).stream()
                .flatMap(type -> Arrays.stream(type.getDeclaredMethods()))
                .filter(method -> method.isAnnotationPresent(DistributedLock.class))
                .filter(method -> method.isAnnotationPresent(Transactional.class))
                .map(Method::getName)
                .toList();

        /*
         * verify
         */
        assertThat(both).isEmpty();
        assertThat(PartyService.class.isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(PartyOpener.class.isAnnotationPresent(Transactional.class)).isFalse();
    }

    private static Method method(Class<?> type, String name) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> method.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
