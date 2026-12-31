package axiom

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Timestamp
import java.util.UUID
import kotlinx.serialization.json.*

/** PostgreSQL through a small connection pool. Plain SQL: the schema is small and stays readable. */
class Db(url: String, user: String, password: String) {
    private val pool =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = url
                username = user
                this.password = password
                maximumPoolSize = 10
            }
        )

    fun <T> use(block: (Connection) -> T): T = pool.connection.use(block)

    /** Rows as JSON objects, column names as keys. */
    fun rows(sql: String, vararg args: Any?): List<JsonObject> = use { c ->
        c.prepareStatement(sql).use { s ->
            bind(s, args)
            s.executeQuery().use { r ->
                val out = ArrayList<JsonObject>()
                while (r.next()) out += row(r)
                out
            }
        }
    }

    fun one(sql: String, vararg args: Any?): JsonObject? = rows(sql, *args).firstOrNull()

    fun exec(sql: String, vararg args: Any?): Int = use { c ->
        c.prepareStatement(sql).use { s ->
            bind(s, args)
            s.executeUpdate()
        }
    }

    private fun bind(s: java.sql.PreparedStatement, args: Array<out Any?>) =
        args.forEachIndexed { i, a ->
            when (a) {
                is UUID -> s.setObject(i + 1, a)
                is JsonElement ->
                    s.setObject(
                        i + 1,
                        org.postgresql.util.PGobject().apply {
                            type = "jsonb"
                            value = a.toString()
                        },
                    )
                is java.time.Instant -> s.setTimestamp(i + 1, Timestamp.from(a))
                null -> s.setObject(i + 1, null)
                else -> s.setObject(i + 1, a)
            }
        }

    private fun row(r: ResultSet) = buildJsonObject {
        val m = r.metaData
        for (i in 1..m.columnCount) {
            val name =
                m.getColumnLabel(i)
                    .split('_')
                    .mapIndexed { k, w -> if (k == 0) w else w.replaceFirstChar(Char::uppercase) }
                    .joinToString("") // snake_case -> camelCase
            put(
                name,
                when (val v = r.getObject(i)) {
                    null -> JsonNull
                    is Number -> JsonPrimitive(v)
                    is Boolean -> JsonPrimitive(v)
                    is Timestamp -> JsonPrimitive(v.toInstant().toString())
                    is org.postgresql.util.PGobject ->
                        if (v.type.startsWith("json")) Json.parseToJsonElement(v.value ?: "null") else JsonPrimitive(v.value)
                    else -> JsonPrimitive(v.toString())
                },
            )
        }
    }

    fun migrate() = use { c -> c.createStatement().use { it.execute(SCHEMA) } }

    companion object {
        val SCHEMA =
            """
            create extension if not exists pgcrypto;
            create table if not exists users (
              id uuid primary key default gen_random_uuid(), email text unique not null, name text not null,
              role text not null check (role in ('owner','rider')), pass_hash text not null, created_at timestamptz not null default now());
            alter table users add column if not exists kart text not null default '';
            alter table users add column if not exists colour int not null default 0;
            create table if not exists tracks (
              id uuid primary key default gen_random_uuid(), owner_id uuid not null references users(id), name text not null, city text not null default '',
              lat double precision not null, lon double precision not null, length_m double precision not null, width_m double precision not null,
              source text not null, map jsonb not null, created_at timestamptz not null default now());
            create table if not exists rooms (
              id uuid primary key default gen_random_uuid(), owner_id uuid not null references users(id), name text not null, code text unique not null,
              created_at timestamptz not null default now());
            create table if not exists room_members (room_id uuid references rooms(id) on delete cascade, user_id uuid references users(id), joined_at timestamptz not null default now(), primary key (room_id, user_id));
            create table if not exists sessions (
              id uuid primary key default gen_random_uuid(), kind text not null check (kind in ('track','friends')), host_id uuid not null references users(id),
              track_id uuid not null references tracks(id), room_id uuid references rooms(id), code text unique not null, title text not null,
              status text not null default 'open' check (status in ('open','live','finished')), weather jsonb,
              created_at timestamptz not null default now(), started_at timestamptz, ended_at timestamptz);
            create table if not exists session_riders (
              session_id uuid references sessions(id) on delete cascade, user_id uuid references users(id), kart text not null default '',
              status text not null default 'joined' check (status in ('joined','ready','driving','uploaded','processed','failed')),
              best_lap double precision, laps jsonb, summary jsonb, error text, joined_at timestamptz not null default now(), primary key (session_id, user_id));
            create index if not exists sessions_track on sessions(track_id, created_at desc);
            create table if not exists recordings (
              user_id uuid not null references users(id) on delete cascade, name text not null, track_id uuid references tracks(id),
              session_id uuid references sessions(id) on delete set null, bytes bigint not null default 0,
              status text not null default 'uploaded', engine text, best_lap double precision, laps jsonb, summary jsonb, error text,
              started_at timestamptz, ended_at timestamptz, created_at timestamptz not null default now(), primary key (user_id, name));
            alter table recordings add column if not exists added_by uuid references users(id); -- the race's host, for a rider who could not upload
            create table if not exists friends ( -- both ways: a row for each of the two
              user_id uuid not null references users(id) on delete cascade, friend_id uuid not null references users(id) on delete cascade,
              created_at timestamptz not null default now(), primary key (user_id, friend_id));
            create table if not exists session_watchers (
              session_id uuid references sessions(id) on delete cascade, user_id uuid references users(id), joined_at timestamptz not null default now(), primary key (session_id, user_id));
        """
                .trimIndent()
    }
}
