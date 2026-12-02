package com.paiban.foundation.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GradeRepository extends JpaRepository<Grade, Long> {

    List<Grade> findBySemesterIdOrderBySortOrderAscNameAsc(Long semesterId);

    /** Management list: soft-deleted rows disappear, disabled ones stay visible. */
    List<Grade> findBySemesterIdAndDeletedAtIsNullOrderBySortOrderAscNameAsc(Long semesterId);

    Optional<Grade> findBySemesterIdAndName(Long semesterId, String name);

    Optional<Grade> findBySemesterIdAndDingtalkDeptId(Long semesterId, Long dingtalkDeptId);

    boolean existsBySemesterIdAndName(Long semesterId, String name);
}
