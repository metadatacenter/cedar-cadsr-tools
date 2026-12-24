package org.metadatacenter.cadsr.ingestor.direct;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.metadatacenter.cadsr.ingestor.direct.plan.Inventory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CategoryHierarchyCollapseTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  void collapsesRedundantAncestorsAndTracksCadsrRoot() throws Exception {
    String treeJson = """
        {
          "@id": "root",
          "schema:identifier": "ROOT-CATEGORY-ID",
          "attachable": false,
          "children": [
            {
              "@id": "cde",
              "schema:identifier": "CDE-CATEGORY-ID",
              "attachable": false,
              "children": [
                {
                  "@id": "cadsr",
                  "schema:identifier": "CADSR-CATEGORY-ID",
                  "attachable": true,
                  "children": [
                    {
                      "@id": "ctx",
                      "schema:identifier": "CADSR-CATEGORY-ID/CTEP_V1",
                      "attachable": false,
                      "children": [
                        {
                          "@id": "scheme",
                          "schema:identifier": "CADSR-CATEGORY-ID/CTEP_V1/100_V1",
                          "attachable": false,
                          "children": [
                            {
                              "@id": "parent-csi",
                              "schema:identifier": "CADSR-CATEGORY-ID/CTEP_V1/100_V1/1_V1",
                              "attachable": true,
                              "children": [
                                {
                                  "@id": "child-csi",
                                  "schema:identifier": "CADSR-CATEGORY-ID/CTEP_V1/100_V1/1_V1/2_V1",
                                  "attachable": true,
                                  "children": []
                                }
                              ]
                            },
                            {
                              "@id": "sibling-csi",
                              "schema:identifier": "CADSR-CATEGORY-ID/CTEP_V1/100_V1/3_V1",
                              "attachable": true,
                              "children": []
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
              ]
            }
          ]
        }
        """;
    Inventory inventory = Inventory.of(List.of(), List.of(), java.util.Map.of());
    var method = Inventory.class.getDeclaredMethod("indexCategories", com.fasterxml.jackson.databind.JsonNode.class);
    method.setAccessible(true);
    method.invoke(inventory, JSON.readTree(treeJson));

    assertEquals("cadsr", inventory.cadsrRootCategoryId());
    assertEquals(List.of("child-csi", "sibling-csi"),
        inventory.collapseToMostSpecific(List.of("ctx", "scheme", "parent-csi", "child-csi", "sibling-csi")));
    assertEquals(List.of(), inventory.collapseToMostSpecific(List.of("ctx", "scheme")));
  }
}
