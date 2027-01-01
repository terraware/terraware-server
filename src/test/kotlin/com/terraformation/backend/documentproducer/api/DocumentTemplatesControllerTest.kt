package com.terraformation.backend.documentproducer.api

import com.terraformation.backend.api.ControllerIntegrationTest
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.skyscreamer.jsonassert.JSONAssert
import org.skyscreamer.jsonassert.JSONCompareMode
import org.springframework.test.web.servlet.get

class DocumentTemplatesControllerTest : ControllerIntegrationTest() {
  private val path = "/api/v1/document-producer/templates"

  @Nested
  inner class ListDocumentTemplates {
    @Test
    fun `returns document template details`() {
      val documentTemplateId = insertDocumentTemplate(name = "Feasibility Study")
      insertVariableManifest(documentTemplateId = documentTemplateId)
      val otherDocumentTemplateId = insertDocumentTemplate(name = "Other Document Template")

      val response = mockMvc.get(path).andExpect { status { isOk() } }.andReturn().response
      JSONAssert.assertEquals(
          """
                {
                  "documentTemplates": [
                    {
                      "id": $documentTemplateId,
                      "name": "Feasibility Study",
                      "variableManifestId": ${inserted.variableManifestId}
                    },
                    {
                      "id": $otherDocumentTemplateId,
                      "name": "Other Document Template"
                    }
                  ],
                  "status": "ok"
                }"""
              .trimIndent(),
          response.contentAsString,
          JSONCompareMode.NON_EXTENSIBLE,
      )
    }
  }
}
