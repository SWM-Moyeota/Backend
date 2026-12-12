package team.codingforest.moyeota.matching.party;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import team.codingforest.moyeota.common.exception.BusinessException;
import team.codingforest.moyeota.common.exception.ErrorCode;
import team.codingforest.moyeota.common.redis.LockErrorCode;
import team.codingforest.moyeota.matching.exception.MatchingErrorCode;
import team.codingforest.moyeota.matching.party.domain.Capacity;
import team.codingforest.moyeota.matching.party.domain.Location;
import team.codingforest.moyeota.matching.party.domain.Parties;
import team.codingforest.moyeota.matching.party.domain.Party;
import team.codingforest.moyeota.matching.party.domain.enums.PartyStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 *  방 행 잠금 없이 Redis 락만으로 동시 요청이 한 줄로 처리되는지 실제 서비스와 Postgres 로 본다.
 *  락이 걸리지 않으면 두 요청이 같은 방을 읽고 각자 저장해 정원을 넘기거나 나간 멤버가 되살아난다
 */
@SpringBootTest(properties = "spring.profiles.active=dev")
class PartyLockConcurrencyPostgresTest {
    // 다른 테스트가 남긴 방과 섞이지 않게 울산 좌표를 쓴다
    private static final Location DEPARTURE = new Location(35.5384, 129.3114);
    private static final Location DESTINATION = new Location(35.5396, 129.2560);
    private static final int THREADS = 8;

    @Autowired PartyService partyService;
    @Autowired Parties parties;
    @Autowired JdbcTemplate jdbc;

    // 이전 실행이 남긴 참여 기록과 겹치지 않게 매번 새 번호를 쓴다
    private final long base = ThreadLocalRandom.current().nextLong(5_000_000_000L, 6_000_000_000L);
    private final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
    private final List<Long> created = new ArrayList<>();

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        created.forEach(id -> {
            jdbc.update("DELETE FROM user_match_room WHERE match_id = ?", id);
            jdbc.update("DELETE FROM match_room WHERE id = ?", id);
        });
    }

    @RepeatedTest(5)
    void 정원이_두_자리_남은_방에_여럿이_동시에_참여해도_정원을_넘지_않는다() throws Exception {
        Long partyId = room(3, base);

        List<ErrorCode> failures = new ArrayList<>();
        int succeeded = runTogether(failures, THREADS, i -> () -> partyService.join(partyId, base + 1 + i));

        Party party = parties.findById(partyId).orElseThrow();
        assertThat(party.getMembers()).as("정원 3명을 넘지 않는다").hasSize(3);
        assertThat(memberRows(partyId)).isEqualTo(3);
        assertThat(succeeded).isEqualTo(2);
        assertThat(failures).hasSize(THREADS - 2)
                .allMatch(code -> code == MatchingErrorCode.PARTY_FULL || code == LockErrorCode.LOCK_BUSY);
        assertThat(party.getStatus()).isEqualTo(PartyStatus.ACTIVE);
    }

    @RepeatedTest(5)
    void 같은_사용자가_서로_다른_방에_동시에_참여하면_한_방에만_들어간다() throws Exception {
        long joiner = base + 100;
        List<Long> partyIds = new ArrayList<>();
        for (int i = 0; i < 4; i++) partyIds.add(room(3, base + i));

        List<ErrorCode> failures = new ArrayList<>();
        int succeeded = runTogether(failures, partyIds.size(), i -> () -> partyService.join(partyIds.get(i), joiner));

        Integer joinedRooms = jdbc.queryForObject("SELECT count(*) FROM user_match_room WHERE user_id = ?", Integer.class, joiner);
        assertThat(joinedRooms).as("한 사용자는 실시간 방 하나에만 있다").isEqualTo(1);
        assertThat(succeeded).isEqualTo(1);
        assertThat(failures).hasSize(partyIds.size() - 1)
                .allMatch(code -> code == MatchingErrorCode.ALREADY_JOINED_OTHER_PARTY || code == LockErrorCode.LOCK_BUSY);
    }

    @RepeatedTest(5)
    void 남은_두_사람이_동시에_나가면_방이_비고_닫힌다() throws Exception {
        long host = base;
        long member = base + 1;
        Long partyId = room(3, host, member);

        List<ErrorCode> failures = new ArrayList<>();
        int succeeded = runTogether(failures, 2, i -> () -> {
            partyService.leave(partyId, i == 0 ? host : member);
            return null;
        });

        Party party = parties.findById(partyId).orElseThrow();
        assertThat(failures).isEmpty();
        assertThat(succeeded).isEqualTo(2);
        assertThat(party.getMembers()).as("앞선 나가기를 보지 못하면 한 사람이 남는다").isEmpty();
        assertThat(memberRows(partyId)).isZero();
        assertThat(party.getStatus()).isEqualTo(PartyStatus.CANCELED);
    }

    @RepeatedTest(5)
    void 마지막_자리_참여와_기존_멤버의_나가기가_겹쳐도_두_변경이_모두_남는다() throws Exception {
        long host = base;
        long leaver = base + 1;
        long joiner = base + 2;
        Long partyId = room(3, host, leaver);

        List<ErrorCode> failures = new ArrayList<>();
        int succeeded = runTogether(failures, 2, i -> () -> {
            if (i == 0) partyService.join(partyId, joiner);
            else partyService.leave(partyId, leaver);
            return null;
        });

        Party party = parties.findById(partyId).orElseThrow();
        assertThat(failures).isEmpty();
        assertThat(succeeded).isEqualTo(2);
        assertThat(party.getMembers()).extracting(m -> m.getMemberId())
                .as("한쪽 저장이 다른 쪽을 덮어쓰지 않는다").containsExactlyInAnyOrder(host, joiner);
        assertThat(memberRows(partyId)).isEqualTo(2);
    }

    private interface Task {
        Callable<?> at(int index);
    }

    private int runTogether(List<ErrorCode> failures, int count, Task task) throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Callable<?> body = task.at(i);
            futures.add(pool.submit(() -> {
                start.await();
                return body.call();
            }));
        }
        start.countDown();

        int succeeded = 0;
        for (Future<?> future : futures) {
            try {
                future.get();
                succeeded++;
            } catch (ExecutionException e) {
                assertThat(e.getCause()).isInstanceOf(BusinessException.class);
                failures.add(((BusinessException) e.getCause()).getErrorCode());
            }
        }
        return succeeded;
    }

    private Long room(int capacity, long hostId, long... memberIds) {
        Party party = Party.create(hostId, DEPARTURE, DESTINATION, "울산역", "태화강역", new Capacity(capacity), Instant.now(),
                12000, 25, "_p~iF~ps|U_ulLnnqC");
        for (long memberId : memberIds) party.join(memberId, Instant.now());

        Long id = parties.save(party).getId();
        created.add(id);
        return id;
    }

    private int memberRows(Long partyId) {
        return jdbc.queryForObject("SELECT count(*) FROM user_match_room WHERE match_id = ?", Integer.class, partyId);
    }
}
