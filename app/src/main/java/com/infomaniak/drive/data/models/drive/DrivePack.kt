/*
 * Infomaniak kDrive - Android
 * Copyright (C) 2024 Infomaniak Network SA
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.infomaniak.drive.data.models.drive

import com.infomaniak.core.common.utils.ApiEnum
import com.infomaniak.core.common.utils.apiEnumValueOfOrNull
import io.realm.RealmObject
import io.realm.annotations.RealmClass
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@RealmClass(embedded = true)
open class DrivePack(
    var id: Int = 0,
    var name: String = "",
    @SerialName("capabilities")
    private var _capabilities: DrivePackCapabilities? = DrivePackCapabilities()
) : RealmObject() {

    val capabilities: DrivePackCapabilities
        get() = _capabilities ?: DrivePackCapabilities()

    val type: DrivePackType? get() = apiEnumValueOfOrNull<DrivePackType>(name)

    enum class DrivePackType(override val apiValue: String) : ApiEnum {
        FREE("free"), // Old offer pack, now replaced by [KSuite.Perso.Free]
        SOLO("solo"), // Old offer pack, now replaced by [KSuite.Perso.Plus]
        TEAM("team"), // Old offer pack, will hopefully be replaced someday
        PRO("pro"), // Old offer pack, will hopefully be replaced someday
        MY_KSUITE("my_ksuite"), // [KSuite.Perso.Free]
        MY_KSUITE_PLUS("my_ksuite_plus"), // [KSuite.Perso.Plus]
        KSUITE_ESSENTIAL("ksuite_essential"), // [KSuite.Pro.Free]
        KSUITE_STANDARD("ksuite_standard"), // [KSuite.Pro.Standard]
        KSUITE_PRO("ksuite_pro"), // [KSuite.Pro.Business]
        KSUITE_ENTREPRISE("ksuite_entreprise"), // [KSuite.Pro.Enterprise]
    }
}
