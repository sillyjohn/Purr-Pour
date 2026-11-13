import {BarChart, Bar, XAxis, YAxis, Tooltip, ResponsiveContainer, PieChart, Pie, Cell} from "recharts";
import type {Analytics} from "@workspace/api-client-react";

const colors = ["#61A9BD", "#CED14E", "#DD83C9", "#8CCEDE"];
export function SalesCharts({data, least}: {data: Analytics; least: boolean}) {
  const ranking = [...data.rankings].sort((a, b) => (least ? a.units - b.units : b.units - a.units) || a.name.localeCompare(b.name));
  return <div className="admin-chart-grid">
    <section className="admin-chart-card"><h3>{least ? "Least sold items" : "Best sellers"}</h3><p className="admin-chart-caption">Units sold · complete ranking in the table below</p>
      {data.unitsSold > 0 ? <div style={{height: Math.max(240, ranking.length * 34)}} aria-label="Item units chart"><ResponsiveContainer width="100%" height="100%"><BarChart data={ranking} layout="vertical" margin={{left: 5, right: 25}} accessibilityLayer>
        <XAxis type="number" allowDecimals={false} domain={[0, "auto"]} /><YAxis type="category" dataKey="name" width={150} tick={{fontSize: 12}} /><Tooltip /><Bar dataKey="units" fill={colors[0]} isAnimationActive={false} />
      </BarChart></ResponsiveContainer></div> : <p>No eligible units sold in this period.</p>}
    </section>
    <section className="admin-chart-card"><h3>Category mix</h3><p className="admin-chart-caption">Units by immutable category snapshot</p>
      {data.unitsSold > 0 ? <div style={{height: 300}} aria-label="Category units chart"><ResponsiveContainer width="100%" height="100%"><PieChart accessibilityLayer><Pie data={data.categoryTotals} nameKey="name" dataKey="units" outerRadius="65%" isAnimationActive={false} label={({name, value}) => `${name}: ${value}`}>
        {data.categoryTotals.map((r, i) => <Cell key={r.id} fill={colors[i % colors.length]} />)}
      </Pie><Tooltip /></PieChart></ResponsiveContainer></div> : <p>No category sales in this period.</p>}
    </section>
    <section className="admin-chart-card"><h3>Order-time pattern</h3><p className="admin-chart-caption">Original placement hour · {data.timezone} · excludes practice</p>
      <div style={{height: 240}}><ResponsiveContainer width="100%" height="100%"><BarChart data={data.byHour} accessibilityLayer>
        <XAxis dataKey="label" /><YAxis type="number" allowDecimals={false} domain={[0, "auto"]} /><Tooltip /><Bar dataKey="orders" fill={colors[0]} isAnimationActive={false} />
      </BarChart></ResponsiveContainer></div>
    </section>
  </div>;
}
