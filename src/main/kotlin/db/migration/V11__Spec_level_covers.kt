package db.migration

import io.reqlith.spectest.SpecCoversUpgrade
import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context

/**
 * Verification specs link requirements on the spec line instead of on rules, examples and probes: moves the keys of
 * every stored spec (see [SpecCoversUpgrade]). Specs that do not parse are left for their authors.
 */
@Suppress("ktlint:standard:class-naming", "ClassName")
class V11__Spec_level_covers : BaseJavaMigration() {
    override fun migrate(context: Context) {
        val connection = context.connection
        val upgraded = connection.createStatement().use { statement ->
            statement.executeQuery("select id, source from verification_spec").use { rows ->
                buildList {
                    while (rows.next()) SpecCoversUpgrade.upgrade(rows.getString("source"))?.let { add(rows.getString("id") to it) }
                }
            }
        }
        connection.prepareStatement("update verification_spec set source = ? where id = ?").use { update ->
            upgraded.forEach { (id, source) ->
                update.setString(1, source)
                update.setString(2, id)
                update.executeUpdate()
            }
        }
    }
}
