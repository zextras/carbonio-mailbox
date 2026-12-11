// SPDX-FileCopyrightText: 2022 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: GPL-2.0-only

package com.zimbra.cs.db;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.db.DbPool.DbConnection;
import com.zimbra.cs.mailbox.Mailbox;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

public final class DbFolderTotals {

  public record Totals(
      long itemCount,
      int unread,
      long totalSize,
      int deletedCount,
      int deletedUnread,
      int highestModseq,
      long version) {

    public Totals plus(Totals other) {
      return new Totals(
          itemCount + other.itemCount,
          unread + other.unread,
          totalSize + other.totalSize,
          deletedCount + other.deletedCount,
          deletedUnread + other.deletedUnread,
          Math.max(highestModseq, other.highestModseq),
          0);
    }
  }

  private DbFolderTotals() {}

  public static void add(Mailbox mbox, int folderId, Totals delta) throws ServiceException {
    DbConnection conn = mbox.getOperationConnection();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "INSERT INTO folder_totals (account_id, folder_id, item_count, unread, total_size,"
                + " deleted_count, deleted_unread, highest_modseq, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)"
                + " ON DUPLICATE KEY UPDATE item_count = item_count + VALUES(item_count),"
                + " unread = unread + VALUES(unread), total_size = total_size + VALUES(total_size),"
                + " deleted_count = deleted_count + VALUES(deleted_count),"
                + " deleted_unread = deleted_unread + VALUES(deleted_unread),"
                + " highest_modseq = GREATEST(highest_modseq, VALUES(highest_modseq)),"
                + " version = version + 1")) {
      bind(stmt, mbox.getAccountId(), folderId, delta);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("updating totals of folder " + folderId, e);
    }
  }

  public static void set(Mailbox mbox, int folderId, Totals totals) throws ServiceException {
    DbConnection conn = mbox.getOperationConnection();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "INSERT INTO folder_totals (account_id, folder_id, item_count, unread, total_size,"
                + " deleted_count, deleted_unread, highest_modseq, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)"
                + " ON DUPLICATE KEY UPDATE item_count = VALUES(item_count),"
                + " unread = VALUES(unread), total_size = VALUES(total_size),"
                + " deleted_count = VALUES(deleted_count), deleted_unread = VALUES(deleted_unread),"
                + " highest_modseq = VALUES(highest_modseq), version = version + 1")) {
      bind(stmt, mbox.getAccountId(), folderId, totals);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("setting totals of folder " + folderId, e);
    }
  }

  public static void insertIfMissing(Mailbox mbox, int folderId, Totals totals)
      throws ServiceException {
    DbConnection conn = mbox.getOperationConnection();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "INSERT INTO folder_totals (account_id, folder_id, item_count, unread, total_size,"
                + " deleted_count, deleted_unread, highest_modseq, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)"
                + " ON DUPLICATE KEY UPDATE account_id = account_id")) {
      bind(stmt, mbox.getAccountId(), folderId, totals);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("creating totals of folder " + folderId, e);
    }
  }

  public static Map<Integer, Totals> load(Mailbox mbox) throws ServiceException {
    return load(mbox.getOperationConnection(), mbox.getAccountId());
  }

  public static Map<Integer, Totals> load(DbConnection conn, String accountId)
      throws ServiceException {
    Map<Integer, Totals> totals = new HashMap<>();
    try (PreparedStatement stmt =
        conn.prepareStatement(
            "SELECT folder_id, item_count, unread, total_size, deleted_count, deleted_unread,"
                + " highest_modseq, version FROM folder_totals WHERE account_id = ?")) {
      stmt.setString(1, accountId);
      try (ResultSet rs = stmt.executeQuery()) {
        while (rs.next()) {
          totals.put(
              rs.getInt(1),
              new Totals(
                  rs.getLong(2),
                  rs.getInt(3),
                  rs.getLong(4),
                  rs.getInt(5),
                  rs.getInt(6),
                  rs.getInt(7),
                  rs.getLong(8)));
        }
      }
    } catch (SQLException e) {
      throw ServiceException.FAILURE("loading folder totals of account " + accountId, e);
    }
    return totals;
  }

  public static void deleteAll(DbConnection conn, String accountId) throws ServiceException {
    try (PreparedStatement stmt =
        conn.prepareStatement("DELETE FROM folder_totals WHERE account_id = ?")) {
      stmt.setString(1, accountId);
      stmt.executeUpdate();
    } catch (SQLException e) {
      throw ServiceException.FAILURE("deleting folder totals of account " + accountId, e);
    }
  }

  private static void bind(PreparedStatement stmt, String accountId, int folderId, Totals totals)
      throws SQLException {
    stmt.setString(1, accountId);
    stmt.setInt(2, folderId);
    stmt.setLong(3, totals.itemCount());
    stmt.setInt(4, totals.unread());
    stmt.setLong(5, totals.totalSize());
    stmt.setInt(6, totals.deletedCount());
    stmt.setInt(7, totals.deletedUnread());
    stmt.setInt(8, totals.highestModseq());
  }
}
