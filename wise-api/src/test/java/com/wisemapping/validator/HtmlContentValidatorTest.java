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

    @org.junit.jupiter.params.ParameterizedTest(name = "allows {0}")
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
            "a topic about JavaScript | <topic central='true' text='Learn Java Script: basics'/>",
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
