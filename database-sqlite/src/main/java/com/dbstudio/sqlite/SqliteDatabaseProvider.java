package com.dbstudio.sqlite;

import com.dbstudio.spi.ConnectionAdapter;
import com.dbstudio.spi.ConnectionField;
import com.dbstudio.spi.DatabaseCapabilities;
import com.dbstudio.spi.DatabaseCapability;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.ExecutionPlanAdapter;
import com.dbstudio.spi.FieldType;
import com.dbstudio.spi.MetadataAdapter;
import com.dbstudio.spi.SqlDialect;
import java.util.Arrays;
import java.util.List;

/** SQLite 数据库提供器：支持本地数据库文件连接、元数据浏览和 SQLite 方言。 */
public final class SqliteDatabaseProvider implements DatabaseProvider {
    private final ConnectionAdapter connections = new SqliteConnectionAdapter();
    private final MetadataAdapter metadata = new SqliteMetadataAdapter();
    private final SqlDialect dialect = new SqliteDialect();

    @Override
    public String id() {
        return "sqlite";
    }

    @Override
    public String displayName() {
        return "SQLite";
    }

    @Override
    public List<ConnectionField> connectionFields() {
        return Arrays.asList(
                new ConnectionField("filePath", "数据库文件", FieldType.FILE, true, "",
                        "本地 SQLite 数据库文件路径（.db / .sqlite / .sqlite3）"),
                new ConnectionField("timeoutSeconds", "锁等待超时（秒）", FieldType.INTEGER, true, "10",
                        "数据库被锁定时等待的最长时间"));
    }

    @Override
    public DatabaseCapabilities capabilities() {
        return DatabaseCapabilities.of(
                DatabaseCapability.CATALOGS,
                DatabaseCapability.TABLES,
                DatabaseCapability.VIEWS,
                DatabaseCapability.INDEXES,
                DatabaseCapability.TRIGGERS);
    }

    @Override
    public ConnectionAdapter connections() {
        return connections;
    }

    @Override
    public MetadataAdapter metadata() {
        return metadata;
    }

    @Override
    public SqlDialect dialect() {
        return dialect;
    }

    @Override
    public ExecutionPlanAdapter executionPlans() {
        return null;
    }
}
