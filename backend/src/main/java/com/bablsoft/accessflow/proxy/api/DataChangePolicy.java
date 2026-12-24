package com.bablsoft.accessflow.proxy.api;

/**
 * How the executor records changes on one datasource (#1656).
 *
 * @param maxRows            most rows one execution may change while it is recorded
 * @param rejectUnrecordable refuse an UPDATE or DELETE that cannot be recorded instead of running
 *                           it without a record
 */
public record DataChangePolicy(int maxRows, boolean rejectUnrecordable) {
}
