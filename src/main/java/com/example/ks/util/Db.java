package com.example.ks.util;

import org.springframework.stereotype.Component;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

@Component
public class Db {
    private final DataSource ds;
    public Db(DataSource ds) { this.ds = ds; }

    public List<Map<String, Object>> query(String sql, Object... args) {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), rs.getObject(i));
                    list.add(row);
                }
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return list;
    }

    public int update(String sql, Object... args) {
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    /** 查询单行，没有则返回 null */
    public Map<String, Object> queryOne(String sql, Object... args) {
        List<Map<String, Object>> rows = query(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 查询单个数值，常用于 COUNT / SUM */
    public long queryLong(String sql, Object... args) {
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    /**
     * 调用返回结果集的存储过程（如 sp_free_rooms），把第一个结果集映射成行列表。
     * 用 CallableStatement 的 {CALL ...} 语法，参数仍走占位符绑定，不拼接 SQL。
     */
    public List<Map<String, Object>> callQuery(String callSql, Object... args) {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection c = ds.getConnection(); CallableStatement cs = c.prepareCall(callSql)) {
            for (int i = 0; i < args.length; i++) cs.setObject(i + 1, args[i]);
            try (ResultSet rs = cs.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), rs.getObject(i));
                    list.add(row);
                }
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
        return list;
    }

    /**
     * 调用审批借用的存储过程 sp_audit_borrow(borrow_id, action, approver, OUT result)。
     * OUT 参数必须在同一次调用中通过 registerOutParameter 取出，所以单独封装。
     *
     * @return 存储过程写入出参的中文结果，如“成功：已批准”“失败：……”
     */
    public String callAuditBorrow(int borrowId, String action, String approver) {
        try (Connection c = ds.getConnection();
             CallableStatement cs = c.prepareCall("{CALL sp_audit_borrow(?,?,?,?)}")) {
            cs.setInt(1, borrowId);
            cs.setString(2, action);
            cs.setString(3, approver);
            cs.registerOutParameter(4, Types.VARCHAR);
            cs.execute();
            return cs.getString(4);
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    /** 插入并返回自增主键（候补登记后要算排队位置） */
    public int insertReturningKey(String sql, Object... args) {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    /**
     * 调用取消借用的存储过程 sp_cancel_borrow(borrow_id, operator, OUT result)。
     * 过程内部负责：状态改为已取消、已批准时删除 room_lock、按顺序递补候补队列。
     */
    public String callCancelBorrow(int borrowId, String operator) {
        try (Connection c = ds.getConnection();
             CallableStatement cs = c.prepareCall("{CALL sp_cancel_borrow(?,?,?)}")) {
            cs.setInt(1, borrowId);
            cs.setString(2, operator);
            cs.registerOutParameter(3, Types.VARCHAR);
            cs.execute();
            return cs.getString(3);
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    /**
     * 在一个事务里执行多条更新（级联删除用）。
     * work 里任何一步抛异常都会整体回滚，避免「子记录删了、主记录还在」的半截状态。
     * 注意 work 里必须用 {@link #update(Connection, String, Object...)} 执行语句，才会落在同一个连接上。
     */
    public void tx(java.util.function.Consumer<Connection> work) {
        try (Connection c = ds.getConnection()) {
            boolean oldAuto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                work.accept(c);
                c.commit();
            } catch (RuntimeException e) {
                try { c.rollback(); } catch (SQLException ignore) { }
                throw e;
            } finally {
                try { c.setAutoCommit(oldAuto); } catch (SQLException ignore) { }
            }
        } catch (SQLException e) { throw new RuntimeException(e); }
    }

    /** 在事务连接上执行一条更新，不单独提交（配合 {@link #tx} 使用） */
    public int update(Connection c, String sql, Object... args) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps.executeUpdate();
        } catch (SQLException e) { throw new RuntimeException(e); }
    }
}
