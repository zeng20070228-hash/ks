package com.example.ks.dao;

import com.example.ks.util.Db;
import com.example.ks.util.PasswordUtil;
import org.springframework.stereotype.Repository;

import java.util.Map;

@Repository
public class UserDao {

    private final Db db;

    public UserDao(Db db) {
        this.db = db;
    }

    public Map<String, Object> findByUsername(String username) {
        return db.queryOne(
                "SELECT user_id, username, password, real_name, role FROM sys_user WHERE username = ?",
                username);
    }

    public boolean exists(String username) {
        return db.queryLong("SELECT COUNT(*) FROM sys_user WHERE username = ?", username) > 0;
    }

    public long count() {
        return db.queryLong("SELECT COUNT(*) FROM sys_user");
    }

    public void insert(String username, String rawPassword, String realName, String role) {
        db.update("INSERT INTO sys_user(username, password, real_name, role) VALUES (?,?,?,?)",
                username, PasswordUtil.hash(rawPassword), realName, role);
    }
}
