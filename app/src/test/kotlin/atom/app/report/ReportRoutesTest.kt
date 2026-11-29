package atom.app.report

import atom.app.ui.report.ReportRoutes
import atom.automation.AutomationFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportRoutesTest {
    @Test
    fun plainReportHasNoConversation() {
        assertEquals("report", ReportRoutes.forConversation(null))
        assertEquals("report", ReportRoutes.forConversation(""))
        assertTrue(ReportRoutes.matches("report"))
        assertNull(ReportRoutes.conversationOf("report"))
        assertFalse(ReportRoutes.screenCaptured("report"))
    }

    @Test
    fun conversationRouteFromDrawerOrNotification() {
        val route = ReportRoutes.forConversation("abc-123")
        assertTrue(ReportRoutes.matches(route))
        assertEquals("abc-123", ReportRoutes.conversationOf(route))
        assertFalse(ReportRoutes.screenCaptured(route), "only the chat's action captures the screen")
    }

    @Test
    fun chatActionRouteCarriesTheCapture() {
        val route = ReportRoutes.forConversation("abc-123", screenCaptured = true)
        assertTrue(ReportRoutes.matches(route))
        assertEquals("abc-123", ReportRoutes.conversationOf(route))
        assertTrue(ReportRoutes.screenCaptured(route))
        assertFalse(ReportRoutes.screenCaptured("report/screen/"), "no conversation, no capture")
    }

    @Test
    fun otherRoutesAreNotReports() {
        assertFalse(ReportRoutes.matches("reports"))
        assertFalse(ReportRoutes.matches("general/about"))
    }

    @Test
    fun scheduledTaskNoticeOpensTheSameRoute() {
        assertEquals(ReportRoutes.forConversation("c7"), AutomationFeature.reportRoute("c7"))
        assertEquals(ReportRoutes.forConversation(null), AutomationFeature.reportRoute(null))
    }
}
