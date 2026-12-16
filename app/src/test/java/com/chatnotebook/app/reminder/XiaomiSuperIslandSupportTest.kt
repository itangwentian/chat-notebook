package com.chatnotebook.app.reminder

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class XiaomiSuperIslandSupportTest {
    @Test fun protocolThreeOrHigherWithPermissionIsSupported() {
        assertTrue(XiaomiSuperIslandSupport.isAvailable(3, true))
        assertTrue(XiaomiSuperIslandSupport.isAvailable(4, true))
    }

    @Test fun lowerProtocolVersionIsUnsupported() {
        assertFalse(XiaomiSuperIslandSupport.isAvailable(2, true))
        assertFalse(XiaomiSuperIslandSupport.isAvailable(0, true))
    }

    /** 协议版本读不到（非小米设备或读取抛异常）一律视为不支持。 */
    @Test fun unreadableProtocolVersionIsUnsupported() {
        assertFalse(XiaomiSuperIslandSupport.isAvailable(null, true))
    }

    /** 权限查询抛异常或明确返回不可用时都不附加岛参数。 */
    @Test fun unavailableFocusPermissionIsUnsupported() {
        assertFalse(XiaomiSuperIslandSupport.isAvailable(3, null))
        assertFalse(XiaomiSuperIslandSupport.isAvailable(3, false))
    }

    @Test fun defaultEnvironmentIsUnsupportedWithoutCrash() {
        assertFalse(XiaomiSuperIslandSupport.isAvailable(RuntimeEnvironment.getApplication()))
    }
}
