package com.terraformation.backend.util

import java.io.OutputStream
import javax.xml.stream.XMLOutputFactory
import javax.xml.stream.XMLStreamWriter

internal fun writeXmlDocument(
    output: OutputStream,
    declarationEncoding: String = "UTF-8",
    content: XMLStreamWriter.() -> Unit,
) {
  val writer = XMLOutputFactory.newFactory().createXMLStreamWriter(output, "UTF-8")
  try {
    writer.writeStartDocument(declarationEncoding, "1.0")
    writer.content()
    writer.writeEndDocument()
    writer.flush()
  } finally {
    writer.close()
  }
}

internal inline fun XMLStreamWriter.element(name: String, content: () -> Unit) {
  writeStartElement(name)
  content()
  writeEndElement()
}

internal fun XMLStreamWriter.textElement(name: String, text: String) {
  element(name) { writeCharacters(text) }
}
