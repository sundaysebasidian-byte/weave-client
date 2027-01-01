//! GTK frame-clock driver for the finite brand transition. No timer is kept
//! when idle, and app/system reduced-motion choices override interpolation.
use gtk::{glib, prelude::*};
use std::{cell::RefCell, rc::Rc};
use weave_linux_foundation::motion::Motion;

#[derive(Clone, Copy, Debug)]
pub struct FrameStats {
    pub draws: u32,
    pub intermediate: u32,
    pub ticks: u32,
    pub last: f64,
}
impl Default for FrameStats {
    fn default() -> Self { Self { draws:0,intermediate:0,ticks:0,last:-1.0 } }
}
struct Inner {
    model: RefCell<Motion>,
    callback: RefCell<Option<gtk::TickCallbackId>>,
    observations: RefCell<FrameStats>,
    observe: bool,
}
#[derive(Clone)]
pub struct NativeMotion(Rc<Inner>);
fn now() -> u64 { glib::monotonic_time().max(0) as u64 }
fn system_reduced() -> bool {
    gtk::Settings::default().is_some_and(|s| !s.is_gtk_enable_animations())
}
impl NativeMotion {
    pub fn new(observe: bool) -> Self {
        Self(Rc::new(Inner { model:RefCell::new(Motion::default()),callback:RefCell::new(None),
            observations:RefCell::new(FrameStats::default()),observe }))
    }
    pub fn retarget(&self,area:&gtk::DrawingArea,open:bool,app_reduced:bool) {
        let instant=now();
        let reduced=app_reduced||system_reduced();
        self.0.model.borrow_mut().retarget(open,instant,reduced);
        let active=self.0.model.borrow().sample(instant).1;
        if !active {
            if let Some(id)=self.0.callback.borrow_mut().take(){id.remove();}
            area.queue_draw();
            return;
        }
        if self.0.callback.borrow().is_none() {
            let weak=Rc::downgrade(&self.0);
            let id=area.add_tick_callback(move |area,clock| {
                let Some(inner)=weak.upgrade() else{return glib::ControlFlow::Break;};
                let instant=clock.frame_time().max(0) as u64;
                if system_reduced() {
                    let target=inner.model.borrow().target();
                    inner.model.borrow_mut().retarget(target,instant,true);
                }
                if inner.observe {
                    let mut stats=inner.observations.borrow_mut();
                    stats.ticks=stats.ticks.saturating_add(1);
                }
                area.queue_draw();
                let active=inner.model.borrow().sample(instant).1;
                if active {
                    glib::ControlFlow::Continue
                } else {
                    // Returning Break removes this GTK callback; forget its
                    // token without removing an already finishing callback.
                    let target=inner.model.borrow().target();
                    // Frame-clock timestamps may lead the draw's monotonic
                    // timestamp slightly; finalize the exact endpoint now.
                    inner.model.borrow_mut().retarget(target,now(),true);
                    inner.callback.borrow_mut().take();
                    glib::ControlFlow::Break
                }
            });
            *self.0.callback.borrow_mut()=Some(id);
        }
        area.queue_draw();
    }
    pub fn value_for_draw(&self) -> f64 {
        let value=self.0.model.borrow().sample(now()).0;
        if self.0.observe {
            let mut stats=self.0.observations.borrow_mut();
            stats.draws=stats.draws.saturating_add(1);
            if value>0.001&&value<0.999 {stats.intermediate=stats.intermediate.saturating_add(1);}
            stats.last=value;
        }
        value
    }
    pub fn active(&self) -> bool {self.0.callback.borrow().is_some()}
    pub fn observations(&self) -> FrameStats {*self.0.observations.borrow()}
    pub fn reset_observations(&self) {*self.0.observations.borrow_mut()=FrameStats::default();}
}
