package com.paiban.integration.org;

/** 家校通讯录确认落库的汇总结果。 */
public record HomeSchoolSyncResult(
        boolean success,
        String message,
        int gradesCreated,
        int gradesUpdated,
        int classesCreated,
        int classesUpdated,
        int skipped,
        long elapsedMs) {

    public static HomeSchoolSyncResult failed(String message, long elapsedMs) {
        return new HomeSchoolSyncResult(false, message, 0, 0, 0, 0, 0, elapsedMs);
    }
}
