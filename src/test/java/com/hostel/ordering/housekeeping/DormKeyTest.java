package com.hostel.ordering.housekeeping;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class DormKeyTest {
    @Test
    void groupsEveryLiveDormBedByRoom() {
        String[] rooms = {"102", "103", "2O3", "204", "302", "401"};
        int[] bedCounts = {6, 4, 6, 8, 10, 10};
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < rooms.length; i++) {
            String room = rooms[i];
            for (int bed = 1; bed <= bedCounts[i]; bed++) {
                assertThat(DormKey.of(room + "-" + bed)).isEqualTo(new DormKey.Dorm(room, "Room " + room));
            }
            keys.add(DormKey.of(room + "-1").key());
        }
        assertThat(keys).hasSize(rooms.length);
    }

    @Test
    void trimsAndNormalizesKeyWhilePreservingDisplayCase() {
        assertThat(DormKey.of(" 2o3-1 ")).isEqualTo(new DormKey.Dorm("2O3", "Room 2o3"));
        assertThat(DormKey.of("2o3-1").key()).isEqualTo(DormKey.of("2O3-6").key());
        assertThat(DormKey.of("203-1").key()).isNotEqualTo(DormKey.of("2O3-1").key());
    }

    @Test
    void privateAndUnmappedRoomsGetTheirOwnKeys() {
        for (String room : new String[]{"101", "201", "202", "301"}) {
            assertThat(DormKey.of(room)).isEqualTo(new DormKey.Dorm(room, "Room " + room));
        }
        assertThat(DormKey.of(" Garden-Room ")).isEqualTo(new DormKey.Dorm("GARDEN-ROOM", "Room Garden-Room"));
    }

    @Test
    void rejectsMissingNames() {
        assertThatIllegalArgumentException().isThrownBy(() -> DormKey.of(null));
        assertThatIllegalArgumentException().isThrownBy(() -> DormKey.of(" \t "));
    }
}
