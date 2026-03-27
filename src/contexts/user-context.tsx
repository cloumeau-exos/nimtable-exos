/*
 * Copyright 2026 Nimtable
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

"use client"

import * as React from "react"
import { useQuery } from "@tanstack/react-query"

interface PolarisUser {
  email: string
  roles: string[]
  catalogs: string[]
}

interface UserContextType {
  user: PolarisUser | null
  isLoading: boolean
  isAdmin: boolean
  logout: () => void
}

const UserContext = React.createContext<UserContextType | undefined>(undefined)

export function UserProvider({ children }: { children: React.ReactNode }) {
  const { data: user, isLoading } = useQuery<PolarisUser | null>({
    queryKey: ["currentUser"],
    queryFn: async () => {
      const res = await fetch("/api/me")
      if (!res.ok) {
        if (res.status === 401) {
          return null
        }
        throw new Error("Failed to fetch user info")
      }
      return res.json()
    },
    retry: false,
    staleTime: 5 * 60 * 1000, // 5 minutes
  })

  const isAdmin = React.useMemo(
    () => user?.roles?.includes("iceberg-admin") ?? false,
    [user]
  )

  const logout = React.useCallback(() => {
    window.location.href = "/oauth2/sign_out?rd=/"
  }, [])

  return (
    <UserContext.Provider
      value={{
        user: user ?? null,
        isLoading,
        isAdmin,
        logout,
      }}
    >
      {children}
    </UserContext.Provider>
  )
}

export function useUser() {
  const context = React.useContext(UserContext)
  if (context === undefined) {
    throw new Error("useUser must be used within a UserProvider")
  }
  return context
}
