package mpvcensor.db;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

public class DBSchema {
	private final String database;
	private final Set<Table> tables;
	
	public DBSchema(String database, Set<Table> tables) {
		this.database = database;
		this.tables = tables;
	}
	
	public DBSchema(String database) {
		this(database, new HashSet<>());
	}
	
	public Set<Table> getTables() {
		return tables;
	}
	
	public String getDatabase() {
		return database;
	}
	
	public Table getTableByName(String tableName) {
		for (Table t : tables) {
			if (t.getTableName().equalsIgnoreCase(tableName)) {
				return t;
			}
		}
		return null;
	}
	
	public Map<String,Integer> getPredicateToArityMap() {
		Map<String,Integer> map = new HashMap<>();
		tables.forEach(t -> map.put(t.getTableName(), t.getArity()));
		return map;
	}
	
	public void addTable(Table table) {
		this.tables.add(table);
	}
	
	public void removeTable(Table table) {
		this.tables.add(table);
	}

	// Get the DBSchema from created connection
	public static DBSchema loadSchemaFromConnection(Connection conn) throws SQLException {
		DatabaseMetaData metaData = conn.getMetaData();
		DBSchema dbSchema = new DBSchema("abox");
		String dbName = conn.getCatalog();
		System.out.println("DB NAME: " + dbName);

		ResultSet tables = metaData.getTables(dbName, null, "%", new String[]{"TABLE"});
		while (tables.next()) {
			String tableName = tables.getString("TABLE_NAME");

			ResultSet columns = metaData.getColumns(dbName, "PUBLIC", tableName, null);
			List<String> attributeNames = new ArrayList<>();
			while (columns.next()) {
				String columnName = columns.getString("COLUMN_NAME");
				attributeNames.add(columnName);
			}

			Table table = new Table(tableName, attributeNames);
			dbSchema.addTable(table);
		}

		return dbSchema;
	}

}
