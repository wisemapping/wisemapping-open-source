package com.wisemapping.validator;

import com.wisemapping.exceptions.HtmlContentValidationException;
import com.wisemapping.model.Mindmap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(SpringExtension.class)
@SpringBootTest(classes = com.wisemapping.config.AppConfig.class)
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "app.mindmap.note.max-length=10000"
})
class HtmlContentValidatorTest {

    @Mock
    private Mindmap mindmap;

    @Autowired
    private HtmlContentValidator validator;

    @Test
    void testValidateNoteContent_WithinLimit_ShouldNotThrow() {
        // Given
        String noteContent = "This is a short note";

        // When & Then
        assertDoesNotThrow(() -> validator.validateNoteContent(noteContent));
    }

    @Test
    void testValidateNoteContent_ExceedsLimit_ShouldThrow() {
        // Given
        String longNote = "x".repeat(10001); // 10001 characters, exceeding the 10000 limit

        // When & Then
        HtmlContentValidationException exception = assertThrows(
            HtmlContentValidationException.class,
            () -> validator.validateNoteContent(longNote)
        );

        assertEquals("LENGTH", exception.getValidationType());
        assertTrue(exception.getMessage().contains("10000"));
        assertTrue(exception.getMessage().contains("10001"));
    }

    @Test
    void testValidateNoteContent_AtLimit_ShouldNotThrow() {
        // Given
        String noteAtLimit = "x".repeat(10000); // Exactly 10000 characters

        // When & Then
        assertDoesNotThrow(() -> validator.validateNoteContent(noteAtLimit));
    }

    @Test
    void testValidateNoteContent_EmptyContent_ShouldNotThrow() {
        // Given
        String emptyContent = "";

        // When & Then
        assertDoesNotThrow(() -> validator.validateNoteContent(emptyContent));
    }

    @Test
    void testValidateNoteContent_NullContent_ShouldNotThrow() {
        // When & Then
        assertDoesNotThrow(() -> validator.validateNoteContent(null));
    }

    // --- Security blacklist: bypasses found in the security review ---

    @org.junit.jupiter.params.ParameterizedTest(name = "blocks {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
            "upper-case script tag | <topic central='true' text='a'><note contentType='html'><![CDATA[<SCRIPT>x()</SCRIPT>]]></note></topic>",
            "namespaced script outside a note | <topic central='true' text='a'/><h:script xmlns:h='http://www.w3.org/1999/xhtml'>x()</h:script>",
            "XHTML namespace declaration | <topic central='true' text='a'/><h:body xmlns:h='http://www.w3.org/1999/xhtml' onload='x()'/>",
            "SVG namespace declaration | <topic central='true' text='a'/><s:svg xmlns:s='http://www.w3.org/2000/svg'/>",
            "event handler in note HTML | <topic central='true' text='a'><note contentType='html'><![CDATA[<a href='#' onclick='x()'>a</a>]]></note></topic>",
            "event handler after a slash | <topic central='true' text='a'><note contentType='html'><![CDATA[<svg/onload=x()>]]></note></topic>",
            "entity-encoded javascript URL | <topic central='true' text='a' url='java&#115;cript:x()'/>",
            "double-encoded javascript URL in note | <topic central='true' text='a'><note contentType='html'><![CDATA[<a href='java&amp;#x73;cript:x()'>a</a>]]></note></topic>",
            "javascript URL split by a tab | <topic central='true' text='a' url='java&#9;script:x()'/>"
    })
    void blocksScriptBypasses(String name, String body) throws Exception {
        final Mindmap map = new Mindmap();
        map.setXmlStr("<map name='m' version='tango'>" + body + "</map>");

        final HtmlContentValidationException exception = assertThrows(HtmlContentValidationException.class,
                () -> validator.validateHtmlContent(map), name);
        assertEquals("SECURITY", exception.getValidationType());
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> hiddenSpamContent() {
        final String note = "<topic central='true' text='a'><note contentType='html'><![CDATA[%s]]></note></topic>";
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("text hidden with display:none",
                        String.format(note, "<div style=\"display:none\">cheap pills</div>")),
                org.junit.jupiter.params.provider.Arguments.of("a hidden input",
                        String.format(note, "<p><input type=\"hidden\" name=\"spam\"></p>")),
                org.junit.jupiter.params.provider.Arguments.of("ten links in one note",
                        String.format(note, "<a href='https://spam.example'>spam</a>".repeat(10))));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "blocks {0}")
    @org.junit.jupiter.params.provider.MethodSource("hiddenSpamContent")
    void blocksHiddenSpamContent(String name, String body) throws Exception {
        final Mindmap map = new Mindmap();
        map.setXmlStr("<map name='m' version='tango'>" + body + "</map>");

        assertThrows(HtmlContentValidationException.class, () -> validator.validateHtmlContent(map), name);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "blocks {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "script escaped in the text attribute | <note text='%3Cscript%3Ex()%3C/script%3E'/>",
            "script escaped as UTF-16 | <note text='%u003Cscript%u003Ex()'/>",
            "script written with references | <note>&lt;script&gt;x()&lt;/script&gt;</note>",
            "event handler written with references | <note>&lt;p onclick='x()'&gt;a&lt;/p&gt;</note>",
            "event handler in the text attribute | <note text='%3Cp%20onclick%3D%22x()%22%3E'/>",
            "tag split between references and CDATA | <note>&lt;<![CDATA[script>x()]]></note>",
            "script URL in the text attribute | <note text='%3Ca%20href%3D%22javascript%3Ax()%22%3Ea%3C/a%3E'/>",
            "script URL with leading spaces | <note><![CDATA[<a href='  javascript:x()'>a</a>]]></note>",
            "script URL without quotes | <note><![CDATA[<a href=javascript:x()>a</a>]]></note>",
            "script URL after a > in another attribute | <note><![CDATA[<a title='a>b' href='jAvAscript:x()'>a</a>]]></note>",
            "script URL in a style | <note><![CDATA[<p style='background:url(javascript:x())'>a</p>]]></note>",
            "script URL in an unclosed tag | <note><![CDATA[<a href='javascript:x()']]></note>",
            "vbscript URL | <note><![CDATA[<a href='vbscript:x()'>a</a>]]></note>",
            "HTML in a data URL | <note><![CDATA[<a href='data:text/html,x'>a</a>]]></note>",
            "script URL of a link | <link url='javascript:x()' urlType='url'/>",
            "script URL of a link with a leading control character | <link url='&#9; javascript:x()'/>",
            "hidden text written with references | <note>&lt;p style=&quot;display:none&quot;&gt;pills&lt;/p&gt;</note>"
    })
    void blocksWhatIsHiddenInTheWriting(String name, String content) {
        final String xml = "<map name='m' version='tango'><topic central='true' text='a'>" + content + "</topic></map>";
        assertEquals("SECURITY", assertThrows(HtmlContentValidationException.class,
                () -> validator.validateMapXml(1, xml), name).getValidationType());
    }

    @Test
    void blocksTheSameInADocumentThatCanNotBeRead() {
        for (final String content : java.util.List.of("&lt;script&gt;x()", "%3Cscript%3Ex()", "java&#115;cript:x()")) {
            final String broken = "<map><topic text='a'><note>" + content + "</note><broken></topic></map>";
            assertThrows(HtmlContentValidationException.class, () -> validator.validateMapXml(1, broken), content);
        }
    }

    @Test
    void theLinksAreCountedInEachNote() {
        final String link = "<a href='https://example.org'>a</a>";
        final String nine = "<topic text='a'><note><![CDATA[" + link.repeat(9) + "]]></note></topic>";
        final String map = "<map version='tango'><topic central='true' text='c'>%s</topic></map>";
        assertDoesNotThrow(() -> validator.validateMapXml(1, String.format(map, nine.repeat(5))));
        assertThrows(HtmlContentValidationException.class,
                () -> validator.validateMapXml(1, String.format(map, nine + nine.replace("[CDATA[", "[CDATA[" + link))));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "allows {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
            "a topic about JavaScript | <topic central='true' text='Learn Java Script: basics'/>",
            "a topic about JavaScript, with its colon | <topic central='true' text='JavaScript: basics'/>",
            "a map about JavaScript | <topic central='true' text='a'><topic text='vbscript: and data:text/html'/></topic>",
            "a note about JavaScript | <topic central='true' text='a'><note><![CDATA[<p>JavaScript: basics</p>]]></note></topic>",
            "a plain note about JavaScript | <topic central='true' text='a'><note><![CDATA[JavaScript: basics]]></note></topic>",
            "a link that names it | <topic central='true' text='a'><note><![CDATA[<a href='https://example.org/?q=javascript:x'>a</a>]]></note></topic>",
            "an image | <topic central='true' text='a' image='80,43:https://example.org/a.png'/>",
            "a topic that discusses an img tag | <topic central='true' text='The &lt;img&gt; tag'/>",
            "text that looks like a handler outside a tag | <topic central='true' text='set online=true'/>",
            "a regular link in a note | <topic central='true' text='a'><note contentType='html'><![CDATA[<p>Read <a href='https://example.org' target='_blank'>online</a></p>]]></note></topic>",
            "a format element name | <topic central='true' text='a'><note contentType='html'><![CDATA[<p><formatted>x</formatted></p>]]></note></topic>"
    })
    void allowsLegitimateContent(String name, String body) throws Exception {
        final Mindmap map = new Mindmap();
        map.setXmlStr("<map name='m' version='tango'>" + body + "</map>");

        assertDoesNotThrow(() -> validator.validateHtmlContent(map), name);
    }
}
