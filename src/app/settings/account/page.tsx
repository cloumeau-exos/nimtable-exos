"use client"

import { useUser } from "@/contexts/user-context"
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import { Badge } from "@/components/ui/badge"
import { Skeleton } from "@/components/ui/skeleton"
import { Shield, Mail, Database, Info } from "lucide-react"

export default function AccountSettingsPage() {
  const { user, isLoading } = useUser()

  if (isLoading) {
    return (
      <div className="p-6 space-y-6 max-w-2xl">
        <Skeleton className="h-8 w-48" />
        <Skeleton className="h-32 w-full" />
        <Skeleton className="h-32 w-full" />
      </div>
    )
  }

  return (
    <div className="p-6 space-y-6 max-w-2xl">
      <h2 className="text-lg font-semibold">Account</h2>

      {/* Profile Card */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base">Profile</CardTitle>
          <CardDescription>
            Your identity is managed through your organization&apos;s Azure AD
            account.
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-3">
          <div className="flex items-center gap-3">
            <Mail className="h-4 w-4 text-muted-foreground" />
            <span className="text-sm">{user?.email ?? "Unknown"}</span>
          </div>
        </CardContent>
      </Card>

      {/* Roles Card */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base flex items-center gap-2">
            <Shield className="h-4 w-4" />
            Roles
          </CardTitle>
          <CardDescription>
            Your data access permissions are managed by your catalog
            administrator.
          </CardDescription>
        </CardHeader>
        <CardContent>
          {user?.roles && user.roles.length > 0 ? (
            <div className="flex flex-wrap gap-2">
              {user.roles.map((role) => (
                <Badge key={role} variant="secondary">
                  {role}
                </Badge>
              ))}
            </div>
          ) : (
            <p className="text-sm text-muted-foreground">
              No roles assigned. Contact your administrator to request access.
            </p>
          )}
        </CardContent>
      </Card>

      {/* Catalogs Card */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base flex items-center gap-2">
            <Database className="h-4 w-4" />
            Catalogs
          </CardTitle>
          <CardDescription>
            Catalogs available in your Polaris instance.
          </CardDescription>
        </CardHeader>
        <CardContent>
          {user?.catalogs && user.catalogs.length > 0 ? (
            <div className="flex flex-wrap gap-2">
              {user.catalogs.map((catalog) => (
                <Badge key={catalog} variant="outline">
                  {catalog}
                </Badge>
              ))}
            </div>
          ) : (
            <p className="text-sm text-muted-foreground">
              No catalogs available.
            </p>
          )}
        </CardContent>
      </Card>

      {/* Access Info */}
      <div className="flex items-start gap-2 rounded-lg border p-4 text-sm text-muted-foreground">
        <Info className="h-4 w-4 mt-0.5 shrink-0" />
        <p>
          Not seeing what you expect? Contact your catalog administrator to
          request access to additional namespaces or catalogs.
        </p>
      </div>
    </div>
  )
}
