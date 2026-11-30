import React, { useState } from 'react';
import { ColumnDef, SortingState, OnChangeFn } from '@tanstack/react-table';
import {
  Users as UsersIcon,
  Flame,
  Clock,
  BookOpen,
  Calendar,
  Sparkles,
  ExternalLink,
  ShieldCheck,
  Mail,
  AlarmClock,
  ListMusic,
  History,
  Trash2,
  Download
} from 'lucide-react';
import { useUsers, useUserDetails, useDeleteSchedule, adminQueryKeys, useQueryClient } from '../lib/queryClient';
import type { User, UserDetails, UserDirectoryOptions } from '../api/types';
import { DataTable } from '../components/table/DataTable';
import { ColumnHeader } from '../components/table/ColumnHeader';
import { Badge } from '../components/ui/Badge';
import { Modal } from '../components/ui/Modal';
import { GlassCard } from '../components/ui/GlassCard';

export const Users: React.FC = () => {
  const [offset, setOffset] = useState(0);
  const [search, setSearch] = useState('');
  const [account, setAccount] = useState<UserDirectoryOptions['account']>('all');
  const [sorting, setSorting] = useState<SortingState>([]);
  const { data, isLoading, isError, isFetching, refetch } = useUsers(offset, search, undefined, {
    account, sort: sorting[0]?.id, direction: sorting[0]?.desc ? 'desc' : 'asc',
  });
  const updateSorting: OnChangeFn<SortingState> = update => {
    setSorting(previous => typeof update === 'function' ? update(previous) : update);
    setOffset(0);
  };
  const [selectedUserId, setSelectedUserId] = useState<string | null>(null);
  const { data: userDetails, isLoading: isDetailsLoading, isError: isDetailsError } = useUserDetails(selectedUserId || '', {
    enabled: !!selectedUserId
  });
  const queryClient = useQueryClient();

  const deleteScheduleMutation = useDeleteSchedule({
    onSuccess: () => {
      if (selectedUserId) {
        queryClient.invalidateQueries({ queryKey: adminQueryKeys.userDetails(selectedUserId) });
      }
      queryClient.invalidateQueries({ queryKey: adminQueryKeys.users() });
    }
  });

  const handleDeleteSchedule = (scheduleId: string) => {
    deleteScheduleMutation.mutate(scheduleId);
  };

  const handleDownloadDossier = (dossierData: UserDetails) => {
    const jsonString = `data:text/json;charset=utf-8,${encodeURIComponent(
      JSON.stringify(dossierData, null, 2)
    )}`;
    const downloadAnchor = document.createElement('a');
    downloadAnchor.setAttribute('href', jsonString);
    downloadAnchor.setAttribute('download', `listener_dossier_${dossierData.user?.id || 'export'}.json`);
    document.body.appendChild(downloadAnchor);
    downloadAnchor.click();
    downloadAnchor.remove();
  };

  const columns: ColumnDef<User>[] = [
    {
      accessorKey: 'name',
      enableHiding: false,
      size: 280,
      header: ({ column }) => <ColumnHeader column={column} title="Listener" />,
      cell: ({ row }) => {
        const user = row.original;
        return (
          <div className="flex items-center gap-3 w-[248px]">
            <div className="shrink-0 w-8 h-8 rounded-full bg-gradient-to-tr from-white/20 to-white/5 border border-white/10 flex items-center justify-center font-bold text-xs text-white shadow-specular">
              {user.name.charAt(0)}
            </div>
            <div className="flex flex-col min-w-0">
              <span title={user.name} className="text-xs font-semibold text-white truncate">{user.name}</span>
              <span title={user.provider === 'guest' ? user.id : user.email} className="text-[11px] text-white/50 font-mono truncate">
                {user.provider === 'guest' ? `Guest · ${user.id.slice(0, 12)}…` : user.email}
              </span>
            </div>
          </div>
        );
      },
    },
    {
      accessorKey: 'provider',
      header: ({ column }) => <ColumnHeader column={column} title="Account" />,
      cell: ({ row }) => {
        const provider = row.original.provider;
        return (
          <Badge variant={provider === 'google' ? 'cyan' : provider === 'guest' ? 'amber' : 'ghost'} size="sm" className="whitespace-nowrap">
            {provider === 'google' ? 'Google' : provider === 'guest' ? 'Guest' : provider === 'email' ? 'Email' : provider || 'Unknown'}
          </Badge>
        );
      },
    },
    {
      accessorKey: 'totalMinutes',
      header: ({ column }) => <ColumnHeader column={column} title="Listening" />,
      cell: ({ row }) => {
        const mins = row.original.totalMinutes;
        const hrs = Math.floor(mins / 60);
        const remMins = mins % 60;
        return (
          <div className="flex items-center gap-1.5 font-mono text-xs text-emerald-400 font-medium">
            <Clock className="w-3.5 h-3.5 text-emerald-400" />
            <span>{hrs > 0 ? `${hrs}h ${remMins}m` : `${remMins}m`}</span>
          </div>
        );
      },
    },
    {
      accessorKey: 'daysStreak',
      header: ({ column }) => <ColumnHeader column={column} title="Saved streak" />,
      cell: ({ row }) => {
        const streak = row.original.daysStreak;
        return (
          <div className="flex items-center gap-1.5 font-mono text-xs">
            <Flame className="w-3.5 h-3.5 text-amber-400" />
            <span className="text-white font-semibold whitespace-nowrap">{streak} {streak === 1 ? 'day' : 'days'}</span>
          </div>
        );
      },
    },
    {
      accessorKey: 'uniqueSurahs',
      header: ({ column }) => <ColumnHeader column={column} title="Surahs" />,
      cell: ({ row }) => (
        <span className="text-xs text-white/70 font-mono">
          {row.original.uniqueSurahs} / 114
        </span>
      ),
    },
    {
      accessorKey: 'schedulesCount',
      header: ({ column }) => <ColumnHeader column={column} title="Alarms" />,
      cell: ({ row }) => (
        <Badge variant={row.original.schedulesCount > 0 ? 'indigo' : 'ghost'} size="sm" className="whitespace-nowrap">
          {row.original.schedulesCount}
        </Badge>
      ),
    },
    {
      id: 'actions',
      enableHiding: false,
      header: () => <span className="text-right">Profile</span>,
      cell: ({ row }) => {
        const user = row.original;
        return (
          <button
            type="button"
            aria-label={`Inspect ${user.name} (${user.id})`}
            onClick={() => setSelectedUserId(user.id)}
            className="px-2.5 py-1 rounded-lg text-xs bg-white/[0.05] hover:bg-white/[0.1] text-white/80 hover:text-white border border-white/[0.08] transition-all"
          >
            Inspect
          </button>
        );
      },
    },
  ];

  return (
    <div className="flex flex-col gap-6 min-w-0">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold tracking-tight text-white flex items-center gap-2">
            <UsersIcon className="w-6 h-6 text-emerald-400" />
            Users & Listeners
          </h1>
          <p className="text-sm text-white/50 mt-1">
            Browse registered accounts and guests. Listening totals and streaks reflect the last sync.
          </p>
        </div>
      </div>

      {/* TanStack Table Card */}
      <GlassCard className="p-4 lg:p-6 min-w-0">
        {isError ? (
          <div role="alert" className="flex items-center gap-3 text-sm text-red-300 py-4">
            Could not load listeners.
            <button type="button" onClick={() => refetch()} className="underline">Try again</button>
          </div>
        ) : (
        <>
        <DataTable
          columns={columns}
          data={data?.users || []}
          isLoading={isLoading}
          enableGlobalFilter={false}
          enablePagination={false}
          sorting={sorting}
          onSortingChange={updateSorting}
          manualSorting
          tableLabel="Users and listeners"
          columnLabels={{ provider: 'Account', totalMinutes: 'Listening', daysStreak: 'Saved streak', uniqueSurahs: 'Surahs', schedulesCount: 'Alarms' }}
          tableClassName="min-w-[960px]"
          className="[&>div:first-child]:flex-wrap [&>div:first-child]:flex-row [&>div:first-child]:items-end [&>div:first-child>div]:w-full"
          wrapperClassName="[&>div]:max-h-[55vh] [&>div]:overflow-auto [&_th:last-child]:sticky [&_th:last-child]:right-0 [&_th:last-child]:z-20 [&_th:last-child]:bg-[#111114] [&_td:last-child]:sticky [&_td:last-child]:right-0 [&_td:last-child]:z-[1] [&_td:last-child]:bg-[#111114] [&_td]:whitespace-nowrap [&_th:first-child]:sticky [&_th:first-child]:left-0 [&_th:first-child]:z-20 [&_th:first-child]:bg-[#111114] [&_td:first-child]:sticky [&_td:first-child]:left-0 [&_td:first-child]:z-[1] [&_td:first-child]:bg-[#111114]"
          toolbarContent={
            <div className="flex flex-1 flex-wrap items-end gap-3 mr-auto">
              <label className="flex flex-col gap-2 text-xs text-white/60 w-full sm:w-64">
                Search listeners
                <input value={search} onChange={event => { setSearch(event.target.value); setOffset(0); }} className="w-full rounded-lg bg-black/40 border border-white/10 px-3 py-2 text-white focus-visible:outline-emerald-400" placeholder="Name, email, or ID" />
              </label>
              <label className="flex flex-col gap-2 text-xs text-white/60">
                Account type
                <select value={account} onChange={event => { setAccount(event.target.value as UserDirectoryOptions['account']); setOffset(0); }} className="rounded-lg bg-[#111114] border border-white/10 px-3 py-2 text-white">
                  <option value="all">All listeners</option>
                  <option value="registered">Registered accounts</option>
                  <option value="guest">Guests</option>
                </select>
              </label>
            </div>
          }
          emptyState={{title: search || account !== 'all' ? 'No matching listeners' : 'No listeners yet', description: search || account !== 'all' ? 'Try another search or account type.' : 'Listeners will appear after using the app.'}}
        />
        <p className="mt-3 text-xs text-white/40">Scroll the table horizontally to see more columns.</p>
        <div aria-live="polite" className="mt-4 flex flex-wrap items-center justify-between gap-3 text-xs text-white/60">
          <span>{isLoading ? 'Loading listeners…' : `${data?.total ?? 0} matching listeners`}</span>
          <div className="flex items-center gap-3">
            <button type="button" disabled={offset === 0 || isFetching} onClick={() => setOffset(Math.max(0, offset - 50))} className="px-3 py-2 rounded-lg border border-white/10 disabled:opacity-40">Previous</button>
            <span>{data?.users.length ? `${offset + 1}–${offset + data.users.length}` : '0'}</span>
            <button type="button" disabled={isFetching || !data || !data.users.length || offset + data.users.length >= data.total} onClick={() => setOffset(offset + 50)} className="px-3 py-2 rounded-lg border border-white/10 disabled:opacity-40">Next</button>
          </div>
        </div>
        </>
        )}
      </GlassCard>

      {/* User Details Modal */}
      <Modal
        isOpen={!!selectedUserId}
        onClose={() => setSelectedUserId(null)}
        title="Listener profile"
        size="xl"
      >
        {isDetailsError ? (
          <div role="alert" className="p-8 text-red-300 text-xs">Could not load this listener profile.</div>
        ) : isDetailsLoading || !userDetails ? (
          <div className="flex items-center justify-center p-8 text-white/50 text-xs">
            Loading user profile from PostgreSQL database...
          </div>
        ) : (
          <div className="flex flex-col gap-5 p-4 sm:p-6">
            {/* Header Identity */}
            <div className="flex flex-wrap gap-4 items-center justify-between p-4 rounded-xl bg-white/[0.03] border border-white/[0.06]">
              <div className="flex items-center gap-4">
                <div className="w-12 h-12 rounded-xl bg-gradient-to-tr from-emerald-500/30 to-white/20 border border-white/20 flex items-center justify-center text-base font-bold text-white shadow-specular">
                  {userDetails.user.name.charAt(0)}
                </div>
                <div className="flex flex-col">
                  <span className="text-sm font-bold text-white">{userDetails.user.name}</span>
                  <span className="text-xs text-white/50 font-mono break-all">{userDetails.user.provider === 'guest' ? 'Guest account' : userDetails.user.email}</span>
                  <div className="flex flex-wrap items-center gap-2 mt-1">
                    <Badge variant="cyan" className="text-[10px]">
                      {userDetails.user.provider}
                    </Badge>
                    <span className="text-[10px] text-white/50 font-mono break-all">
                      ID: {userDetails.user.id}
                    </span>
                  </div>
                </div>
              </div>
              <button
                onClick={() => handleDownloadDossier(userDetails)}
                className="flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs bg-emerald-500/10 hover:bg-emerald-500/20 text-emerald-400 border border-emerald-500/30 font-medium transition-all"
                title="Export Listener Dossier as JSON"
              >
                <Download className="w-3.5 h-3.5" />
                Download Dossier
              </button>
            </div>

            {/* Quick Stats Grid */}
            <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
              <div className="p-3 rounded-xl bg-white/[0.02] border border-white/[0.05] flex flex-col">
                <span className="text-[10px] text-white/40 uppercase">Listening Time</span>
                <span className="text-base font-bold text-emerald-400 font-mono mt-1">
                  {Math.floor(userDetails.user.totalMinutes / 60)}h {userDetails.user.totalMinutes % 60}m
                </span>
              </div>
              <div className="p-3 rounded-xl bg-white/[0.02] border border-white/[0.05] flex flex-col">
                <span className="text-[10px] text-white/40 uppercase">Saved Streak</span>
                <span className="text-base font-bold text-amber-400 font-mono mt-1">
                  {userDetails.stats.streak} {userDetails.stats.streak === 1 ? 'day' : 'days'}
                </span>
              </div>
              <div className="p-3 rounded-xl bg-white/[0.02] border border-white/[0.05] flex flex-col">
                <span className="text-[10px] text-white/40 uppercase">Top Reciter</span>
                <span className="text-xs font-semibold text-white truncate mt-1">
                  {userDetails.stats.topReciter}
                </span>
              </div>
            </div>

            {/* Configured Daily Alarms */}
            {deleteScheduleMutation.isError && <p role="alert" className="text-xs text-red-300">Could not delete the schedule. Please try again.</p>}
            <div className="flex flex-col gap-2">
              <span className="text-xs font-semibold text-white/80 flex items-center gap-1.5">
                <AlarmClock className="w-3.5 h-3.5 text-purple-400" />
                Configured Recitation Alarms
              </span>
              <div className="flex flex-col gap-2">
                {userDetails.schedules && userDetails.schedules.length > 0 ? (
                  userDetails.schedules.map((sch) => (
                    <div
                      key={sch.id}
                      className="flex items-center justify-between p-3 rounded-xl bg-white/[0.02] border border-white/[0.05] text-xs"
                    >
                      <div className="flex items-center gap-3">
                        <span className="px-2 py-0.5 rounded bg-purple-500/10 text-purple-400 font-mono font-medium border border-purple-500/20">
                          {sch.time}
                        </span>
                        <div className="flex flex-col">
                          <span className="font-medium text-white">{sch.label}</span>
                          <span className="text-[11px] text-white/40">
                            {sch.reciter} • {sch.surahs}
                          </span>
                        </div>
                      </div>
                      <div className="flex items-center gap-2">
                        <Badge variant={sch.enabled ? 'emerald' : 'ghost'} className="text-[10px]">
                          {sch.enabled ? 'Active' : 'Paused'}
                        </Badge>
                        <button
                          onClick={() => handleDeleteSchedule(sch.id)}
                          disabled={deleteScheduleMutation.isPending}
                          className="p-1.5 rounded-lg bg-white/[0.03] hover:bg-red-500/10 text-white/40 hover:text-red-400 border border-white/[0.06] hover:border-red-500/20 transition-all disabled:opacity-50"
                          title="Delete Alarm Schedule"
                        >
                          <Trash2 className="w-3.5 h-3.5" />
                        </button>
                      </div>
                    </div>
                  ))
                ) : (
                  <div className="p-3 rounded-xl bg-white/[0.02] border border-white/[0.05] text-center text-xs text-white/40">
                    No recitation alarms configured.
                  </div>
                )}
              </div>
            </div>

            {/* Custom Playlists */}
            <div className="flex flex-col gap-2">
              <span className="text-xs font-semibold text-white/80 flex items-center gap-1.5">
                <ListMusic className="w-3.5 h-3.5 text-cyan-400" />
                User Created Playlists
              </span>
              <div className="flex flex-col gap-2">
                {userDetails.playlists.map((pl) => (
                  <div
                    key={pl.id}
                    className="flex items-center justify-between p-3 rounded-xl bg-white/[0.02] border border-white/[0.05] text-xs"
                  >
                    <span className="font-medium text-white">{pl.title}</span>
                    <span className="text-white/40 font-mono">{pl.tracks} tracks</span>
                  </div>
                ))}
              </div>
            </div>

            {/* Saved history is not a complete session log. */}
            <div className="flex flex-col gap-2">
              <span className="text-xs font-semibold text-white/80 flex items-center gap-1.5">
                <History className="w-3.5 h-3.5 text-emerald-400" />
                Latest 25 Saved History Entries
              </span>
              <div className="flex flex-col gap-2 max-h-60 overflow-y-auto pr-1">
                {userDetails.history && userDetails.history.length > 0 ? (
                  userDetails.history.map((item) => (
                    <div
                      key={item.id}
                      className="flex items-center justify-between p-3 rounded-xl bg-white/[0.02] border border-white/[0.05] text-xs hover:bg-white/[0.04] transition-all"
                    >
                      <div className="flex items-center gap-3">
                        <div className="w-7 h-7 rounded-lg bg-emerald-500/10 border border-emerald-500/20 flex items-center justify-center font-mono text-[10px] text-emerald-400">
                          {item.surahNumber || 'Q'}
                        </div>
                        <div className="flex flex-col">
                          <span className="font-medium text-white">{item.surahName}</span>
                          <span className="text-[11px] text-white/40">
                            {item.reciterName}
                          </span>
                        </div>
                      </div>
                      <div className="flex items-center gap-3">
                          <span title="Track duration, not time listened" className="text-[11px] text-emerald-400/90 font-mono">
                          {item.duration}
                        </span>
                        <span className="text-[10px] text-white/30 font-mono">
                          {item.playedTime}
                        </span>
                      </div>
                    </div>
                  ))
                ) : (
                  <div className="p-4 rounded-xl bg-white/[0.02] border border-white/[0.05] text-center text-xs text-white/40">
                    No listening history recorded in PostgreSQL for this user yet.
                  </div>
                )}
              </div>
            </div>
          </div>
        )}
      </Modal>
    </div>
  );
};
