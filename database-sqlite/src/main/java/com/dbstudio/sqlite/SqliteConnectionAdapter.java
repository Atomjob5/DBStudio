package com.dbstudio.sqlite;

import com.dbstudio.spi.ConnectionAdapter;
import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.ConnectionTestResult;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.SqlLogCategory;
import com.dbstudio.spi.SqlLogging;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

/**
 * SQLite 本地文件连接适配器。
 *
 * <p>严格校验目标为已存在的本地 SQLite 3 文件（不静默创建空库），并对编辑器会话与只读元数据会话
 * 采用不同的事务提交策略，避免元数据查询残留 SHARED 读锁阻塞写入。</p>
 */
public final class SqliteConnectionAdapter implements ConnectionAdapter {
    private static final Logger LOG = LoggerFactory.getLogger(SqliteConnectionAdapter.class);
    static final int DEFAULT_TIMEOUT_SECONDS = 10;
    private static final int MIN_TIMEOUT_SECONDS = 1;
    private static final int MAX_TIMEOUT_SECONDS = 300;
    private static final byte[] SQLITE_MAGIC_HEADER =
            "SQLite format 3\u0000".getBytes(StandardCharsets.US_ASCII);

    @Override
    public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
        Instant started = Instant.now();
        LOG.info("SQLite连接测试开始 profile={} filePath={}", profile.id(), profile.setting("filePath"));
        try (DatabaseSession session = openSession(profile, true);
             Statement statement = session.jdbcConnection().createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT sqlite_version()")) {
            resultSet.next();
            String version = "SQLite " + resultSet.getString(1);
            ConnectionTestResult result = new ConnectionTestResult(
                    true, "连接成功", version, Duration.between(started, Instant.now()));
            LOG.info("SQLite连接测试完成 profile={} success=true durationMs={}", profile.id(),
                    result.latency().toMillis());
            return result;
        } catch (SQLException | IllegalArgumentException exception) {
            LOG.warn("SQLite连接测试失败 profile={} reason={}", profile.id(), sanitize(exception.getMessage()));
            return ConnectionTestResult.failure(
                    sanitize(exception.getMessage()), Duration.between(started, Instant.now()));
        }
    }

    @Override
    public DatabaseSession connect(ConnectionProfile profile, char[] password) throws SQLException {
        return openSession(profile, false);
    }

    @Override
    public DatabaseSession connectMetadata(ConnectionProfile profile, char[] password) throws SQLException {
        return openSession(profile, true);
    }

    @Override
    public void resetSession(DatabaseSession session, ConnectionProfile profile) throws SQLException {
        Connection connection = session.jdbcConnection();
        if (!connection.getAutoCommit()) {
            session.rollback();
        }
        connection.clearWarnings();
        if (connection.getAutoCommit()) {
            connection.setAutoCommit(false);
        }
    }

    private DatabaseSession openSession(ConnectionProfile profile, boolean autoCommit) throws SQLException {
        Objects.requireNonNull(profile, "profile");
        Path file = validateDatabaseFile(profile);
        int timeoutSeconds = Math.max(MIN_TIMEOUT_SECONDS,
                Math.min(MAX_TIMEOUT_SECONDS, profile.intSetting("timeoutSeconds", DEFAULT_TIMEOUT_SECONDS)));

        SQLiteConfig config = new SQLiteConfig();
        config.setBusyTimeout(timeoutSeconds * 1_000);
        config.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
        config.resetOpenMode(SQLiteOpenMode.CREATE);
        boolean writable = Files.isWritable(file);
        if (writable) {
            config.setOpenMode(SQLiteOpenMode.READWRITE);
        } else {
            config.setReadOnly(true);
        }

        long started = System.nanoTime();
        Connection raw = DriverManager.getConnection(buildJdbcUrl(file), config.toProperties());
        Connection abortSafe = wrapAbortClosesConnection(raw);
        Connection logged = SqlLogging.wrap(abortSafe, SqlLogCategory.CONNECTION);
        if (logged.getAutoCommit() != autoCommit) {
            logged.setAutoCommit(autoCommit);
        }
        LOG.info("SQLite JDBC连接建立 profile={} autoCommit={} readOnly={} durationMs={}",
                profile.id(), autoCommit, !writable, (System.nanoTime() - started) / 1_000_000L);
        return new SqliteJdbcSession(logged);
    }

    public static Path validateDatabaseFile(ConnectionProfile profile) {
        String raw = profile.setting("filePath").trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("数据库文件路径不能为空");
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (raw.startsWith(":") || lower.startsWith("file:")) {
            throw new IllegalArgumentException("SQLite 仅支持本地数据库文件路径，不支持内存库或 URI 模式");
        }
        Path path;
        try {
            path = Paths.get(raw);
        } catch (InvalidPathException exception) {
            throw new IllegalArgumentException("数据库文件路径无效：" + raw, exception);
        }
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException("数据库文件路径必须为绝对路径");
        }
        path = path.normalize();
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("数据库文件不存在：" + path);
        }
        if (Files.isDirectory(path)) {
            throw new IllegalArgumentException("所选路径是目录而非数据库文件：" + path);
        }
        if (!Files.isReadable(path)) {
            throw new IllegalArgumentException("没有数据库文件读取权限：" + path);
        }
        verifySqliteHeader(path);
        return path;
    }

    static String buildJdbcUrl(Path path) {
        return "jdbc:sqlite:" + path.toAbsolutePath().normalize().toString();
    }

    private static void verifySqliteHeader(Path path) {
        try {
            long size = Files.size(path);
            if (size == 0L) {
                return;
            }
            if (size < SQLITE_MAGIC_HEADER.length) {
                throw new IllegalArgumentException("所选文件不是有效的 SQLite 3 数据库文件");
            }
            byte[] header = new byte[SQLITE_MAGIC_HEADER.length];
            try (InputStream input = Files.newInputStream(path)) {
                int readTotal = 0;
                while (readTotal < header.length) {
                    int read = input.read(header, readTotal, header.length - readTotal);
                    if (read < 0) {
                        break;
                    }
                    readTotal += read;
                }
                if (readTotal != header.length || !Arrays.equals(header, SQLITE_MAGIC_HEADER)) {
                    throw new IllegalArgumentException("所选文件不是有效的 SQLite 3 数据库文件");
                }
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("无法读取数据库文件：" + exception.getMessage(), exception);
        }
    }

    /**
     * {@code sqlite-jdbc} 的 {@link Connection#abort(java.util.concurrent.Executor)} 为空操作。
     * 这里将 abort 转发为 close，确保任务管理器强制断开能够真实释放文件句柄与锁。
     */
    private static Connection wrapAbortClosesConnection(final Connection delegate) {
        return (Connection) Proxy.newProxyInstance(
                SqliteConnectionAdapter.class.getClassLoader(),
                new Class<?>[] { Connection.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if ("abort".equals(method.getName()) && args != null && args.length == 1) {
                            delegate.close();
                            return null;
                        }
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException exception) {
                            throw exception.getCause();
                        }
                    }
                });
    }

    private static String sanitize(String message) {
        if (message == null || message.trim().isEmpty()) {
            return "连接失败";
        }
        return message.trim();
    }
}
