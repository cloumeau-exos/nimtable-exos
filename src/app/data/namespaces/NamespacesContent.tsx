"use client"

import {
  ChevronDown,
  ChevronRight,
  FolderIcon,
  Plus,
  Search,
  Table as TableIcon,
} from "lucide-react"
import { useSearchParams } from "next/navigation"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { useEffect, useState } from "react"
import { CreateNamespaceModal } from "@/components/namespace/CreateNamespaceModal"

import { useNamespaces } from "../hooks/useNamespaces"
import { useNamespaceChildren } from "../hooks/useNamespaceChildren"
import { useCatalogs } from "../hooks/useCatalogs"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import Link from "next/link"
import { useRouter } from "next/navigation"
import { DataHierarchyHeader } from "@/components/data/DataHierarchyHeader"
import { namespaceKeyToParts, namespacePartsToKey } from "@/lib/data-loader"

export function NamespacesContent() {
  const router = useRouter()
  const searchParams = useSearchParams()
  const catalogFromUrl = searchParams.get("catalog")
  const namespaceFromUrl = searchParams.get("namespace") || ""
  const namespaceKeyFromUrl = searchParams.get("namespaceKey") || ""
  const searchFromUrl = searchParams.get("search") || ""

  const [selectedCatalog, setSelectedCatalog] = useState<string>(
    catalogFromUrl || "all"
  )
  const [searchQuery, setSearchQuery] = useState<string>(searchFromUrl)
  const [isCreateModalOpen, setIsCreateModalOpen] = useState(false)

  const { catalogs, isLoading: isLoadingCatalogs } = useCatalogs()
  const isHierarchical = selectedCatalog !== "all"
  const { data: namespaceChildren, isLoading: isLoadingChildren } =
    useNamespaceChildren(
      isHierarchical ? selectedCatalog : "",
      namespaceFromUrl || undefined,
      namespaceKeyFromUrl || undefined
    )

  const { namespaces: allNamespaces, isLoading: isLoadingNamespaces } =
    useNamespaces(!isHierarchical ? catalogs || [] : [])

  // Update selected catalog if URL parameter changes
  useEffect(() => {
    if (catalogFromUrl) {
      setSelectedCatalog(catalogFromUrl)
    }
  }, [catalogFromUrl])

  // Update search query if URL parameter changes
  useEffect(() => {
    setSearchQuery(searchFromUrl)
  }, [searchFromUrl])

  const filteredNamespaces = allNamespaces.filter((namespace) => {
    if (selectedCatalog !== "all" && namespace.catalog !== selectedCatalog) {
      return false
    }

    if (
      searchQuery &&
      !namespace.name.toLowerCase().includes(searchQuery.toLowerCase())
    ) {
      return false
    }

    return true
  })

  const isLoading =
    isLoadingCatalogs || (isHierarchical ? isLoadingChildren : isLoadingNamespaces)

  const namespaceParts = (() => {
    const keyParts = namespaceKeyToParts(namespaceKeyFromUrl)
    if (keyParts.length > 0) {
      return keyParts
    }

    return namespaceFromUrl ? namespaceFromUrl.split(".") : []
  })()
  const hierarchicalCount =
    (namespaceChildren?.namespaces.length || 0) +
    (namespaceChildren?.tables.length || 0)

  if (isLoading) {
    return (
      <div className="flex flex-1 items-center justify-center">
        <div className="text-gray-500">Loading...</div>
      </div>
    )
  }

  return (
    <div className="min-h-screen bg-background">
      <DataHierarchyHeader
        current="namespaces"
        catalog={selectedCatalog !== "all" ? selectedCatalog : undefined}
        namespace={namespaceFromUrl || undefined}
        namespaceKey={namespaceKeyFromUrl || undefined}
        count={isHierarchical ? hierarchicalCount : filteredNamespaces.length}
      />

      {!catalogFromUrl && selectedCatalog === "all" && (
        <div className="px-6 pt-4">
          <div className="rounded-lg border border-border bg-muted/30 p-4 text-sm text-muted-foreground">
            You&apos;re viewing{" "}
            <span className="text-foreground">all catalogs</span>. For a clearer
            drill-down experience, start from{" "}
            <Link
              href="/data/catalogs"
              className="text-primary hover:text-primary/80"
            >
              Catalogs
            </Link>{" "}
            and click a catalog to browse its namespaces.
          </div>
        </div>
      )}
      <div className="bg-card border-b border-border px-6 py-4">
        <div className="flex items-center gap-3">
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <Button variant="outline" className="gap-2 bg-card border-input">
                <FolderIcon className="w-4 h-4" />
                {selectedCatalog}
                <ChevronDown className="w-4 h-4" />
              </Button>
            </DropdownMenuTrigger>
            <DropdownMenuContent>
              <DropdownMenuItem onClick={() => setSelectedCatalog("all")}>
                All Catalogs
              </DropdownMenuItem>
              {catalogs?.map((catalog) => (
                <DropdownMenuItem
                  key={catalog}
                  onClick={() => {
                    setSelectedCatalog(catalog)
                    router.push(
                      `/data/namespaces?catalog=${encodeURIComponent(catalog)}`
                    )
                  }}
                >
                  {catalog}
                </DropdownMenuItem>
              ))}
            </DropdownMenuContent>
          </DropdownMenu>
          {!isHierarchical && (
            <div className="flex-1 relative">
              <Search className="absolute left-3 top-1/2 -translate-y-1/2 w-4 h-4 text-muted-foreground" />
              <Input
                type="text"
                placeholder="Search namespaces..."
                className="pl-10 bg-card border-input"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
              />
            </div>
          )}
          <Button
            className="bg-primary hover:bg-primary/90 text-primary-foreground"
            onClick={() => setIsCreateModalOpen(true)}
          >
            <Plus className="w-4 h-4 mr-0" />
            Create new Namespace
          </Button>
        </div>
      </div>

      {/* Create Namespace Modal */}
      <CreateNamespaceModal
        open={isCreateModalOpen}
        onOpenChange={setIsCreateModalOpen}
        catalogs={catalogs || []}
        defaultCatalog={selectedCatalog !== "all" ? selectedCatalog : undefined}
      />

      {isHierarchical && (
        <div className="px-6 py-3 flex items-center gap-1 text-sm border-b border-border bg-card/40">
          <Link
            href={`/data/namespaces?catalog=${encodeURIComponent(selectedCatalog)}`}
            className="text-primary hover:text-primary/80"
          >
            {selectedCatalog}
          </Link>
          {namespaceParts.map((part, index) => {
            const pathName = namespaceParts.slice(0, index + 1).join(".")
            const pathKey = namespacePartsToKey(namespaceParts.slice(0, index + 1))
            const isLast = index === namespaceParts.length - 1

            return (
              <span key={pathKey} className="flex items-center gap-1">
                <ChevronRight className="w-3 h-3 text-muted-foreground" />
                {isLast ? (
                  <span className="text-foreground font-medium">{part}</span>
                ) : (
                  <Link
                    href={`/data/namespaces?catalog=${encodeURIComponent(selectedCatalog)}&namespace=${encodeURIComponent(pathName)}&namespaceKey=${encodeURIComponent(pathKey)}`}
                    className="text-primary hover:text-primary/80"
                  >
                    {part}
                  </Link>
                )}
              </span>
            )
          })}
        </div>
      )}

      <div className="h-[calc(100vh-200px)] overflow-auto p-6">
        <div className="overflow-x-auto">
          {isHierarchical ? (
            <table className="w-full">
              <thead className="bg-table-header border-b border-border">
                <tr>
                  <th className="px-6 py-3 text-left text-xs font-normal text-muted-foreground uppercase tracking-wider">
                    Name
                  </th>
                  <th className="px-6 py-3 text-left text-xs font-normal text-muted-foreground uppercase tracking-wider">
                    Type
                  </th>
                </tr>
              </thead>
              <tbody className="bg-card divide-y divide-border">
                {namespaceChildren?.namespaces.map((namespace) => (
                  <tr
                    key={namespace.key}
                    className="group hover:bg-table-row-hover transition-colors cursor-pointer"
                    onClick={() => {
                      router.push(
                        `/data/namespaces?catalog=${encodeURIComponent(selectedCatalog)}&namespace=${encodeURIComponent(namespace.name)}&namespaceKey=${encodeURIComponent(namespace.key)}`
                      )
                    }}
                  >
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-normal text-card-foreground">
                      <div className="flex items-center gap-2">
                        <FolderIcon className="w-4 h-4 text-muted-foreground" />
                        {namespace.shortName}
                      </div>
                    </td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-muted-foreground">
                      Namespace
                    </td>
                  </tr>
                ))}
                {namespaceChildren?.tables.map((table) => (
                  <tr
                    key={table}
                    className="group hover:bg-table-row-hover transition-colors cursor-pointer"
                    onClick={() => {
                      router.push(
                        `/data/tables/table?catalog=${encodeURIComponent(selectedCatalog)}&namespace=${encodeURIComponent(namespaceFromUrl)}&namespaceKey=${encodeURIComponent(namespaceKeyFromUrl)}&table=${encodeURIComponent(table)}`
                      )
                    }}
                  >
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-normal text-card-foreground">
                      <div className="flex items-center gap-2">
                        <TableIcon className="w-4 h-4 text-muted-foreground" />
                        {table}
                      </div>
                    </td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-muted-foreground">
                      Table
                    </td>
                  </tr>
                ))}
                {namespaceChildren &&
                  namespaceChildren.namespaces.length === 0 &&
                  namespaceChildren.tables.length === 0 && (
                    <tr>
                      <td
                        colSpan={2}
                        className="px-6 py-8 text-center text-gray-500"
                      >
                        No namespaces or tables found
                        <p className="text-sm text-muted-foreground mt-2">
                          Not seeing what you expect? Contact your admin to request access.
                        </p>
                      </td>
                    </tr>
                  )}
              </tbody>
            </table>
          ) : (
            <table className="w-full">
              <thead className="bg-table-header border-b border-border">
                <tr>
                  <th className="px-6 py-3 text-left text-xs font-normal text-muted-foreground uppercase tracking-wider">
                    Namespace
                  </th>
                  <th className="px-6 py-3 text-left text-xs font-normal text-muted-foreground uppercase tracking-wider">
                    Catalog
                  </th>
                  <th className="px-6 py-3 text-left text-xs font-normal text-muted-foreground uppercase tracking-wider">
                    Tables
                  </th>
                </tr>
              </thead>
              <tbody className="bg-card divide-y divide-border">
                {filteredNamespaces.map((namespace) => (
                  <tr
                    key={namespace.id}
                    className="group hover:bg-table-row-hover transition-colors cursor-pointer"
                    onClick={() => {
                      router.push(
                        `/data/tables?catalog=${encodeURIComponent(namespace.catalog)}&namespace=${encodeURIComponent(namespace.name)}&namespaceKey=${encodeURIComponent(namespace.key)}`
                      )
                    }}
                  >
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-normal text-card-foreground">
                      {namespace.name}
                    </td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-muted-foreground">
                      {namespace.catalog}
                    </td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-muted-foreground">
                      {namespace.tableCount}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>

        {!isHierarchical && filteredNamespaces.length === 0 && (
          <div className="py-8 text-center text-gray-500">
            No namespaces found matching your criteria
            <p className="text-sm text-muted-foreground mt-2">
              Not seeing what you expect? Contact your admin to request access.
            </p>
          </div>
        )}
      </div>
    </div>
  )
}
