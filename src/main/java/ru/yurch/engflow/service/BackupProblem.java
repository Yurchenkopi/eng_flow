package ru.yurch.engflow.service;

/**
 * Safe operator message; never construct from external process output, paths,
 * or raw exceptions.
 */
final class BackupProblem extends IllegalStateException {

    BackupProblem(String message) {
        super(message);
    }
}
