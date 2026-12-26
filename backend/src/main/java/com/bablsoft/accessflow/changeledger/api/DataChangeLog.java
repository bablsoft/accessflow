package com.bablsoft.accessflow.changeledger.api;

import java.util.List;

/**
 * The statements recorded for one query.
 *
 * @param valuesReadable whether the viewer may also read the row values
 */
public record DataChangeLog(boolean valuesReadable, List<DataChangeEntryView> entries) {
}
