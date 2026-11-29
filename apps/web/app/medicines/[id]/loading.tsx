export default function Loading() {
  return (
    <div className="space-y-3" aria-busy="true">
      <div className="skeleton h-16 rounded-[18px]" />
      <div className="skeleton h-40 rounded-[18px]" />
      <div className="skeleton h-28 rounded-[18px]" />
    </div>
  );
}
